"""Publish the PR Review Lite risk score after this repository's PR CI completes."""

import json
from pathlib import Path
import re
import sys
from urllib.parse import urlencode

# The scoring and label helpers in review.py are vendored from
# jha0313/skills_repo@7047d5e693b910b53489a55fb1dd361d21098c01.
import review


def target_pr(repo, run, base_branch):
    source = run.get("head_repository")
    if not source:
        return None
    # Fork runs may omit pull_requests. Look up the actual fork branch and require a unique SHA match.
    query = urlencode({"state": "open", "head": f"{source['owner']['login']}:{run['head_branch']}"})
    associated = {item["number"] for item in run["pull_requests"]}
    matches = [
        pr for pr in review.gh(f"repos/{repo}/pulls?{query}", paginate=True)
        if pr["head"]["repo"] and pr["head"]["repo"]["id"] == source["id"]
        and pr["head"]["sha"] == run["head_sha"] and (not associated or pr["number"] in associated)
    ]
    if len(matches) == 1 and matches[0]["base"]["ref"] == base_branch and not matches[0]["draft"]:
        return matches[0]
    return None


def same_revision(pr, expected):
    return (
        pr["state"] == "open" and not pr["draft"]
        and pr["head"]["sha"] == expected["head"]["sha"]
        and pr["base"]["sha"] == expected["base"]["sha"] and pr["base"]["ref"] == expected["base"]["ref"]
    )


def publish(repo, event):
    run = event["workflow_run"]
    if event["action"] != "completed" or run["event"] != "pull_request":
        return
    pr = target_pr(repo, run, event["repository"]["default_branch"])
    if pr is None:
        print("Skipped: no unique open, ready PR on the default branch for this CI result.")
        return

    number, head, base = pr["number"], pr["head"]["sha"], pr["base"]["sha"]
    endpoint = review.pull_path(repo, number)
    details = review.gh(endpoint)
    if not same_revision(details, pr):
        print("Skipped: the PR changed before review.")
        return
    risk = review.score(review.read_files(endpoint, details))
    reviews = endpoint + "/reviews"
    prefix = f"<!-- {review.MARKER} ci {base} {head} "
    version = (run["run_number"], run["run_attempt"])
    previous = []
    for item in review.gh(reviews + "?per_page=100", paginate=True):
        heading = (item.get("body") or "").partition("\n")[0]
        if (item.get("user") or {}).get("login") == "github-actions[bot]" and heading.startswith(prefix):
            match = re.fullmatch(r"(\d+) (\d+) -->", heading.removeprefix(prefix))
            if match:
                previous.append((tuple(map(int, match.groups())), item["id"]))
    latest = max(previous, default=None)
    if latest and latest[0] >= version:
        print("Skipped: this CI result has already been published or superseded.")
        return

    current = review.gh(endpoint)
    if not same_revision(current, pr):
        print("Skipped: the PR changed during review.")
        return

    review.update_label(repo, number, risk["grade"], {label["name"] for label in current["labels"]})
    reasons = "\n".join(f"- {reason.split(' / ', 1)[0]} (+{points})" for points, reason in risk["reasons"])
    body = (
        f"{prefix}{version[0]} {version[1]} -->\n"
        f"**위험 점수: {risk['score']}/100 ({risk['grade'].upper()})**\n\n"
        f"CI 결과: [{run['conclusion']}](https://github.com/{repo}/actions/runs/{run['id']})\n\n"
        f"{reasons}\n\n경로와 변경 규모를 기준으로 분류했습니다. 모델 리뷰와 자동 머지는 실행하지 않습니다."
    )
    if latest:
        review.gh(f"{reviews}/{latest[1]}", method="PUT", data={"body": body})
    else:
        review.gh(reviews, method="POST", data={"body": body, "event": "COMMENT", "commit_id": head})


if __name__ == "__main__":
    publish(sys.argv[1], json.loads(Path(sys.argv[2]).read_text(encoding="utf-8")))
