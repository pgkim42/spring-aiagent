-- 추출 결과를 만든 프롬프트 버전(추출 지시문과 출력 형식의 SHA-256 앞 12자리). 평가 결과와 운영 오류를 프롬프트 변경과 이어 보는 데 쓴다.
-- 이 컬럼이 생기기 전에 추출한 건은 null이다. 체크포인트 형식은 바꾸지 않는다.
alter table expense_claim add column extract_prompt_version varchar(12);
