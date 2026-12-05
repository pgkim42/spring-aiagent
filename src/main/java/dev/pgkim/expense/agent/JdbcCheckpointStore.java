package dev.pgkim.expense.agent;

import org.springframework.ai.agent.ResumeState;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * PostgreSQL에 실행 체크포인트를 저장하는 {@link CheckpointStore}.
 *
 * <p>인메모리/파일 저장소는 인스턴스가 여러 개이거나 프로세스가 재시작되면 승인 대기 중인
 * 실행을 잃는다. 매니저 승인은 몇 시간~며칠 뒤에 오므로, 어느 인스턴스든 재개할 수 있도록
 * DB에 둔다.
 *
 * <p>실행(sessionId + runId)당 최신 스냅샷 한 행만 유지한다. 재개는 항상 마지막 체크포인트에서
 * 시작하므로 이전 스냅샷은 필요 없고, upsert로 덮어써 테이블이 커지지 않게 한다.
 */
@Component
public class JdbcCheckpointStore implements CheckpointStore {

	private final JdbcClient jdbc;
	private final JsonMapper jsonMapper = JsonMapper.builder().build();

	public JdbcCheckpointStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public void save(RunIdentification id, ResumeState snapshot) {
		String json = this.jsonMapper.writerFor(ResumeState.class).writeValueAsString(snapshot);
		this.jdbc.sql("""
				insert into agent_checkpoint (session_id, run_id, snapshot)
				values (?, ?, ?::jsonb)
				on conflict (session_id, run_id)
				do update set snapshot = excluded.snapshot, saved_at = now()
				""")
			.params(id.sessionId(), id.runId(), json)
			.update();
	}

	@Override
	@Nullable
	public ResumeState getLatestSnapshot(RunIdentification id) {
		return this.jdbc.sql("select snapshot::text from agent_checkpoint where session_id = ? and run_id = ?")
			.params(id.sessionId(), id.runId())
			.query(String.class)
			.optional()
			.map(text -> this.jsonMapper.readValue(text, ResumeState.class))
			.orElse(null);
	}

	@Override
	public void delete(RunIdentification id) {
		this.jdbc.sql("delete from agent_checkpoint where session_id = ? and run_id = ?")
			.params(id.sessionId(), id.runId())
			.update();
	}
}
