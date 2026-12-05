package dev.pgkim.expense.agent;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.ai.agent.graph.NodeListener;
import org.springframework.ai.agent.graph.NodeEvent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** 그래프 노드 실행 경로를 기록하는 테스트용 리스너. */
@TestConfiguration
public class NodePathRecorder {

	@Bean
	RecordingNodeListener recordingNodeListener() {
		return new RecordingNodeListener();
	}

	public static class RecordingNodeListener implements NodeListener {

		private final List<String> paths = new CopyOnWriteArrayList<>();

		@Override
		public void onNodeStarted(NodeEvent.NodeStartedEvent e) {
			paths.add(e.path() + e.node());
		}

		public void clear() {
			paths.clear();
		}

		public List<String> paths() {
			return List.copyOf(paths);
		}

	}

}
