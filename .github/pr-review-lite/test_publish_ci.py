import copy
import unittest
from unittest.mock import patch

import publish_ci


REPO = "owner/project"
PULLS = f"repos/{REPO}/pulls"
PR = f"{PULLS}/12"
HEAD = "a" * 40


class PublishCiTest(unittest.TestCase):
    def setUp(self):
        self.pr = {
            "number": 12, "state": "open", "draft": False,
            "head": {"repo": {"id": 42}, "sha": HEAD},
            "base": {"ref": "main", "sha": "b" * 40},
            "labels": [{"name": "risk:low"}, {"name": "keep"}],
        }
        self.candidates = [self.pr]
        self.event = {
            "action": "completed", "repository": {"default_branch": "main"},
            "workflow_run": {
                "event": "pull_request", "id": 123, "run_number": 2, "run_attempt": 1,
                "conclusion": "failure", "head_sha": HEAD, "head_branch": "fix/cards",
                "head_repository": {"id": 42, "owner": {"login": "contributor"}},
                "pull_requests": [],
            },
        }
        self.reviews = []
        self.writes = []
        self.change_on_final_read = False
        self.pr_reads = 0
        transport = patch.object(publish_ci.review, "gh", side_effect=self.github)
        self.api = transport.start()
        self.addCleanup(transport.stop)

    def github(self, endpoint, *, paginate=False, method="GET", data=None):
        labels = f"repos/{REPO}/issues/12/labels"
        if method != "GET":
            self.writes.append((method, endpoint, data))
            if (method, endpoint) == ("POST", labels):
                self.pr["labels"].append({"name": data["labels"][0]})
            elif (method, endpoint) == ("DELETE", labels + "/risk%3Alow"):
                self.pr["labels"].remove({"name": "risk:low"})
            elif (method, endpoint) == ("POST", PR + "/reviews"):
                self.reviews.append({"id": 456, "body": data["body"], "user": {"login": "github-actions[bot]"}})
            elif (method, endpoint) == ("PUT", PR + "/reviews/456"):
                self.reviews[0]["body"] = data["body"]
            else:
                self.fail(f"Unexpected GitHub write: {method} {endpoint}")
            return None

        if endpoint == PULLS + "?state=open&head=contributor%3Afix%2Fcards":
            return copy.deepcopy(self.candidates)
        if endpoint == PR:
            self.pr_reads += 1
            details = {**copy.deepcopy(self.pr), "changed_files": 1}
            if self.change_on_final_read and self.pr_reads == 2:
                details["head"]["sha"] = "c" * 40
            return details
        if endpoint == PR + "/files?per_page=100":
            return [{"filename": "src/Card.java", "additions": 1, "deletions": 0, "patch": "@@ -0,0 +1 @@\n+class Card {}"}]
        if endpoint == PR + "/reviews?per_page=100":
            return copy.deepcopy(self.reviews)
        if endpoint == f"repos/{REPO}/labels?per_page=100":
            return [{"name": "risk:medium"}]
        self.fail(f"Unexpected GitHub read: {endpoint}")

    def publish(self):
        publish_ci.publish(REPO, self.event)

    def test_fork_publication_is_comment_only_and_replay_does_not_duplicate(self):
        self.publish()
        self.assertEqual(self.pr["labels"], [{"name": "keep"}, {"name": "risk:medium"}])
        method, endpoint, payload = self.writes[-1]
        self.assertEqual((method, endpoint), ("POST", PR + "/reviews"))
        self.assertEqual((payload["event"], payload["commit_id"]), ("COMMENT", HEAD))
        self.assertIn("32/100 (MEDIUM)", payload["body"])
        self.assertIn("[failure]", payload["body"])
        self.writes.clear()
        self.publish()
        self.assertEqual(self.writes, [])

    def test_ci_rerun_updates_the_same_comment_and_skips_an_older_attempt(self):
        self.publish()
        self.writes.clear()
        self.event["workflow_run"].update(run_attempt=2, conclusion="success")
        self.publish()
        self.assertEqual([(method, endpoint) for method, endpoint, _ in self.writes], [("PUT", PR + "/reviews/456")])
        self.assertIn("[success]", self.reviews[0]["body"])
        self.writes.clear()
        self.event["workflow_run"].update(run_attempt=1, conclusion="failure")
        self.publish()
        self.assertEqual(self.writes, [])

    def test_never_posts_for_draft_or_ambiguous_fork(self):
        self.pr["draft"] = True
        self.publish()
        self.pr["draft"] = False
        self.candidates.append({**self.pr, "number": 13, "base": {"ref": "release", "sha": "d" * 40}})
        self.publish()
        self.assertEqual(self.writes, [])

    def test_checks_the_live_pr_again_before_publication(self):
        self.change_on_final_read = True
        self.publish()
        self.assertEqual(self.writes, [])

    def test_ignores_push_ci_at_the_entry_point(self):
        self.event["workflow_run"]["event"] = "push"
        self.publish()
        self.api.assert_not_called()
