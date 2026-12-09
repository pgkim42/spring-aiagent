-- 카드사가 보낸 법인카드 승인 내역. 금액, 통화, 승인 시각, 가맹점은 직원이 입력한 영수증이나 모델 출력이 아니라
-- 이 행을 기준으로 판정하고 지급한다. 승인번호는 카드사가 붙인 식별자라 같은 승인을 다시 보내도 한 행만 남는다.
create table card_transaction (
	id            uuid primary key,
	approval_no   varchar(50)    not null unique,
	employee_id   varchar(50)    not null references employee (id),
	amount        numeric(14, 2) not null check (amount > 0),
	currency      varchar(3)     not null,
	approved_at   timestamp      not null,
	merchant_name varchar(100)   not null,
	received_at   timestamptz    not null default now()
);

create index idx_card_transaction_employee on card_transaction (employee_id, approved_at desc);

-- 새 신청은 모두 카드 승인 한 건을 가리킨다. 이 컬럼이 생기기 전의 신청은 null이다.
alter table expense_claim add column card_transaction_id uuid references card_transaction (id);

-- 카드 승인 한 건에는 살아 있는 신청이 하나만 있을 수 있다. 같은 결제를 두 번 신청하는 것을 추측이 아니라 제약으로 막는다.
-- 정보 보완(NEEDS_INFO)이나 취소(CANCELLED)로 끝난 신청은 빼서, 같은 승인 건으로 다시 신청할 수 있게 한다.
create unique index uq_expense_claim_active_card on expense_claim (card_transaction_id)
	where status not in ('NEEDS_INFO', 'CANCELLED');

-- 카드 승인 내역 없이 접수된 옛 신청 중 아직 끝나지 않은 건은 새 흐름(카드 값으로 판정하고 지급)으로 이어 갈 수 없다.
-- 지급 기록이 있는 건은 재시도가 실행 없이 PAID로 맞추므로 그대로 두고, 나머지는 취소하고 체크포인트를 치운다.
delete from agent_checkpoint
where run_id in (select c.id::text from expense_claim c
                 where c.card_transaction_id is null
                   and c.status in ('RECEIVED', 'PENDING_APPROVAL', 'DECIDING', 'FAILED')
                   and not exists (select 1 from payment_request p where p.claim_id = c.id));

update expense_claim c
set status = 'CANCELLED', decision_comment = coalesce(c.decision_comment, '카드 승인 내역 대사 도입 전 신청'),
    updated_at = now()
where c.card_transaction_id is null
  and c.status in ('RECEIVED', 'PENDING_APPROVAL', 'DECIDING', 'FAILED')
  and not exists (select 1 from payment_request p where p.claim_id = c.id);
