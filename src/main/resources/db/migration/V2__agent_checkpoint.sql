create table agent_checkpoint (
	session_id varchar(200) not null,
	run_id     varchar(200) not null,
	snapshot   jsonb        not null,
	saved_at   timestamptz  not null default now(),
	primary key (session_id, run_id)
);
