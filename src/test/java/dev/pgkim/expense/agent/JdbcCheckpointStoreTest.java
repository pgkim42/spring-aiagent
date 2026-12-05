package dev.pgkim.expense.agent;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.ResumeState;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.graph.Graph;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class JdbcCheckpointStoreTest {

	record Approval(boolean approved, String comment) {
	}

	@Autowired
	JdbcClient jdbc;

	private static RunIdentification newRun() {
		String id = UUID.randomUUID().toString();
		return new RunIdentification("session-" + id, "run-" + id);
	}

	private static ModelGraphAgent<String, Approval> agent(ScriptedChatModel chatModel, JdbcCheckpointStore store) {
		var graph = Graph.sequence()
			.inputType(String.class)
			.transform(topic -> "Write a short poem about " + topic)
			.then(AgentNodes.callModel("draft"))
			.transform(AssistantMessage::getText)
			.then(AgentNodes.interrupt("approve", String.class, Approval.class,
					text -> "Publish '%s'?".formatted(text)))
			.build();
		return ModelGraphAgent.builder(graph, chatModel).enable(new CheckpointFeature(store)).build();
	}

	private int rowCount(RunIdentification id) {
		return this.jdbc.sql("select count(*) from agent_checkpoint where session_id = ? and run_id = ?")
			.params(id.sessionId(), id.runId())
			.query(Integer.class)
			.single();
	}

	@Test
	void unknownRunHasNoSnapshotAndDeleteIsHarmless() {
		JdbcCheckpointStore store = new JdbcCheckpointStore(this.jdbc);
		RunIdentification id = newRun();

		assertThat(store.getLatestSnapshot(id)).isNull();
		assertThatCode(() -> store.delete(id)).doesNotThrowAnyException();
	}

	@Test
	void interruptedRunResumesFromNewStoreAndAgentWithoutCallingModelAgain() {
		RunIdentification id = newRun();
		ScriptedChatModel chatModel = new ScriptedChatModel().reply("Petals wake");

		var first = agent(chatModel, new JdbcCheckpointStore(this.jdbc));
		assertThatThrownBy(() -> first.result("spring", id)).isInstanceOfSatisfying(InteractionRequiredException.class,
				e -> assertThat(e.getPayload()).isEqualTo("Publish 'Petals wake'?"));
		assertThat(rowCount(id)).isEqualTo(1);

		// 재시작 시뮬레이션: 새 저장소 + 새 에이전트
		var restarted = agent(chatModel, new JdbcCheckpointStore(this.jdbc));
		Approval resumed = restarted.resumeResult(id, new Approval(true, "Lovely")).output();

		assertThat(resumed).isEqualTo(new Approval(true, "Lovely"));
		assertThat(chatModel.getPrompts()).hasSize(1);
		assertThat(rowCount(id)).isZero();
	}

	@Test
	void savingTwiceKeepsSingleLatestRow() {
		JdbcCheckpointStore store = new JdbcCheckpointStore(this.jdbc);
		RunIdentification id = newRun();
		var agent = agent(new ScriptedChatModel().reply("Petals wake"), store);
		assertThatThrownBy(() -> agent.result("spring", id)).isInstanceOf(InteractionRequiredException.class);
		ResumeState snapshot = store.getLatestSnapshot(id);
		assertThat(snapshot).isNotNull();

		store.save(id, snapshot);
		store.save(id, snapshot);

		assertThat(rowCount(id)).isEqualTo(1);
		assertThat(store.getLatestSnapshot(id)).isNotNull();
	}
}
