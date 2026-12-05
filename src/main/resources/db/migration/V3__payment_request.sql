create table payment_request (
	id bigserial primary key,
	idempotency_key varchar(200) not null unique,
	claim_id uuid not null references expense_claim(id),
	employee_id varchar(50) not null,
	amount numeric(14,2) not null,
	currency varchar(3) not null,
	requested_at timestamptz not null default now()
);
