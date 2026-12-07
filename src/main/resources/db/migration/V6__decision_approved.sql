-- 관리자의 승인/반려 결정 자체를 남긴다. 결정이 실행에 전달되는 도중 멈춘 건을 같은 결정으로 다시 이어 갈 때 쓴다.
-- 이 컬럼이 생기기 전에 결정된 건은 null이며, 결정을 알 수 없으므로 재시도 대상이 아니다.
alter table expense_claim add column decision_approved boolean;
