create table employee (
	id         varchar(50) primary key,
	name       varchar(100) not null,
	role       varchar(20) not null check (role in ('EMPLOYEE', 'MANAGER')),
	manager_id varchar(50) null references employee (id)
);

create table expense_policy (
	category           varchar(30) primary key,
	per_item_limit_krw numeric(12, 0) not null,
	requires_attendees boolean not null,
	allowed_on_weekend boolean not null,
	allowed_late_night boolean not null,
	submit_within_days int not null
);

create table merchant_directory (
	normalized_name varchar(100) primary key,
	display_name    varchar(100) not null,
	category        varchar(30) not null
);

create table expense_claim (
	id                uuid primary key,
	session_id        varchar(100) not null,
	employee_id       varchar(50) not null references employee (id),
	status            varchar(30) not null,
	receipt_text      text not null,
	memo              text,
	reference_date    date not null,
	extracted         jsonb,
	verdict           varchar(30),
	reasons           jsonb,
	review_notes      jsonb,
	approval_question text,
	decided_by        varchar(50),
	decision_comment  text,
	created_at        timestamptz not null default now(),
	updated_at        timestamptz not null default now()
);

create index idx_expense_claim_employee_status on expense_claim (employee_id, status);

insert into employee (id, name, role, manager_id) values ('dave', 'Dave Choi', 'MANAGER', null);
insert into employee (id, name, role, manager_id) values ('bob', 'Bob Park', 'MANAGER', 'dave');
insert into employee (id, name, role, manager_id) values ('alice', 'Alice Kim', 'EMPLOYEE', 'bob');
insert into employee (id, name, role, manager_id) values ('carol', 'Carol Lee', 'EMPLOYEE', 'bob');

insert into expense_policy (category, per_item_limit_krw, requires_attendees, allowed_on_weekend, allowed_late_night, submit_within_days) values
	('MEAL', 50000, true, false, false, 30),
	('TAXI', 30000, false, true, true, 30),
	('LODGING', 150000, false, true, true, 30),
	('BOOKS', 50000, false, true, false, 30),
	('SUPPLIES', 100000, false, false, false, 30),
	('ENTERTAINMENT', 300000, true, false, false, 30),
	('OTHER', 30000, false, false, false, 30);

insert into merchant_directory (normalized_name, display_name, category) values
	('카카오t', '카카오T', 'TAXI'),
	('교보문고', '교보문고', 'BOOKS'),
	('신라호텔', '신라호텔', 'LODGING'),
	('스타벅스', '스타벅스', 'MEAL'),
	('쿠팡', '쿠팡', 'SUPPLIES'),
	('우버', '우버', 'TAXI'),
	('한우명가', '한우명가', 'ENTERTAINMENT');
