#!/usr/bin/env python3
"""CORD v2 분할 하나에서 금액 추출 평가셋(src/test/resources/eval/cord-<분할>-receipts.jsonl)을 만든다.

CORD v2(https://huggingface.co/datasets/naver-clova-ix/cord-v2, CC BY 4.0, NAVER Clova)는 인도네시아 영수증
사진과 사람이 붙인 OCR 단어, 필드 라벨을 담고 있다. 이 스크립트는 사진은 받지 않고, 라벨된 OCR 단어를 원래 줄
순서대로 이어 영수증 텍스트를 만들고, total.total_price 라벨을 정답 금액으로 바꾼다. 합계 라벨이 없는 영수증은 뺀다.
test 분할은 평가와 개선에 쓰고, validation 분할은 프롬프트를 고치는 동안 보지 않는 보류셋으로 쓴다. validation도 구분자 규칙을
넣을 때 한 번 보았으므로, 그 뒤의 프롬프트 수정(통화 규칙)은 train 분할의 앞부분을 새 보류셋으로 써서 확인한다.

test와 validation은 표준 라이브러리만 쓴다. 실행: python3 scripts/build-cord-eval.py [test|validation] [앞에서 받을 행 수]
(기본값 test, 전부). train은 datasets-server가 행을 내주지 않으므로(이미지가 든 parquet 행 그룹이 스캔 한도를 넘는다) parquet 파일을
HTTP 범위 요청으로 열어 ground_truth 열만 읽는다. 그래서 pyarrow가 필요하다:
uv run --with pyarrow --with fsspec --with aiohttp python3 scripts/build-cord-eval.py train 100
"""

import json
import re
import sys
import urllib.request
from pathlib import Path

DATASET = "naver-clova-ix/cord-v2"
SPLITS = ("test", "validation", "train")
PAGE = 10
RESOURCES = Path(__file__).resolve().parent.parent / "src/test/resources/eval"


def fetch_json(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        return json.load(response)


def fetch_rows(split, limit, revision):
    if split == "train":
        return fetch_parquet_rows(split, limit, revision)
    rows = []
    offset = 0
    while True:
        page = fetch_json(
            f"https://datasets-server.huggingface.co/rows?dataset={DATASET}&config=default"
            f"&split={split}&offset={offset}&length={PAGE}")
        rows.extend(r["row"]["ground_truth"] for r in page["rows"])
        offset += PAGE
        if offset >= min(page["num_rows_total"], limit):
            return rows[:limit]


def fetch_parquet_rows(split, limit, revision):
    """분할의 parquet 조각을 순서대로 열어 ground_truth 열만 읽는다. 이미지 열은 받지 않는다."""
    import fsspec
    import pyarrow.parquet as pq

    files = sorted(entry["path"] for entry in fetch_json(
        f"https://huggingface.co/api/datasets/{DATASET}/tree/{revision}/data")
        if entry["path"].startswith(f"data/{split}-"))
    rows = []
    for path in files:
        url = f"https://huggingface.co/datasets/{DATASET}/resolve/{revision}/{path}"
        with fsspec.open(url, block_size=1 << 20) as handle:
            rows.extend(pq.ParquetFile(handle).read(columns=["ground_truth"]).column(0).to_pylist())
        if len(rows) >= limit:
            break
    return rows[:limit]


def receipt_text(gt):
    """라벨된 단어를 OCR 줄(row_id)로 묶고, 줄은 세로 위치, 줄 안의 단어는 가로 위치 순서로 잇는다."""
    rows = {}
    for line in gt["valid_line"]:
        for word in line["words"]:
            quad = word["quad"]
            rows.setdefault(word["row_id"], []).append(((quad["y1"] + quad["y3"]) / 2, quad["x1"], word["text"]))
    ordered = sorted(rows.values(), key=lambda words: sum(w[0] for w in words) / len(words))
    return "\n".join(" ".join(w[2] for w in sorted(words, key=lambda w: w[1])) for words in ordered)


def strip_total(raw):
    """'Rp' 접두어와 끝의 두 자리 소수(.00, ,00)를 뗀다. 인도네시아 루피아는 실제로 소수 단위를 쓰지 않는다."""
    return re.sub(r"[.,]\d{2}$", "", re.sub(r"^Rp\.?\s*", "", raw.strip()))


def parse_amount(raw):
    """CORD 합계 표기를 정수 금액으로 바꾼다. 접두어와 소수를 뗀 뒤 남은 . 과 , 는 모두 천 단위 구분자로 본다."""
    value = strip_total(raw)
    if not re.fullmatch(r"\d{1,3}([.,]\d{3})+|\d+", value):
        raise ValueError(f"알 수 없는 합계 표기: {raw!r}")
    return int(re.sub(r"[.,]", "", value))


def format_tags(raw):
    tags = []
    if raw.strip().startswith("Rp"):
        tags.append("rp-prefix")
    if re.search(r"[.,]\d{2}$", raw.strip()):
        tags.append("decimal-cents")
    body = strip_total(raw)
    if "." in body:
        tags.append("dot-thousands")
    elif "," in body:
        tags.append("comma-thousands")
    else:
        tags.append("no-separator")
    return tags


def main():
    split = sys.argv[1] if len(sys.argv) > 1 else "test"
    if split not in SPLITS:
        sys.exit(f"분할은 {', '.join(SPLITS)} 중 하나다: {split}")
    limit = int(sys.argv[2]) if len(sys.argv) > 2 else sys.maxsize
    output = RESOURCES / f"cord-{split}-receipts.jsonl"
    revision = fetch_json(f"https://huggingface.co/api/datasets/{DATASET}")["sha"]
    rows = fetch_rows(split, limit, revision)
    lines = []
    skipped = []
    for index, raw_gt in enumerate(rows):
        gt = json.loads(raw_gt)
        total = gt["gt_parse"].get("total")
        raw_total = total.get("total_price") if isinstance(total, dict) else None
        if not isinstance(raw_total, str):
            skipped.append(index)
            continue
        lines.append(json.dumps({
            "id": f"cord-{split}-{index:03d}",
            "source": {"dataset": DATASET, "revision": revision, "split": split, "index": index},
            "receiptText": receipt_text(gt),
            "rawTotal": raw_total,
            "expectedAmount": parse_amount(raw_total),
            "tags": format_tags(raw_total),
        }, ensure_ascii=False))
    output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{output}: {len(lines)}건 (revision {revision}), 합계 라벨 없음 {len(skipped)}건 제외 {skipped}",
          file=sys.stderr)


if __name__ == "__main__":
    main()
