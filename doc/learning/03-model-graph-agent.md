# 03. ModelGraphAgent로 그래프 에이전트 만들기

## 무엇을 배웠나

- **ModelGraphAgent vs ChatClientAgent**: ChatClientAgent는 "프롬프트 한 번 → 응답 한 번"이 전부라 흐름을 코드로 통제할 곳이 없다. ModelGraphAgent는 노드와 엣지로 흐름을 직접 그리고, 그 안에서 모델 호출·도구 호출·순수 코드를 섞는다.
- **그래프 모양**: `accept → extract(서브그래프: ToolCallLoop) → evaluate → finish`. `extract`만 LLM이 일하고, `evaluate`는 `PolicyEvaluator`를 부르는 결정적 노드다.
- **서브그래프 vs 서브에이전트**: 서브그래프는 같은 에이전트 안에서 모델·도구·대화를 공유한다. 서브에이전트는 별도 에이전트라 대화와 도구가 분리된다. 여기서는 도구 호출 루프가 같은 대화를 이어야 하므로 서브그래프다.
- **타입 안전한 엣지**: 노드 입출력 타입이 엣지 연결 시점에 컴파일러로 검사된다. 잘못 이은 그래프는 실행 전에 빌드가 깨진다.
- **실행 저장소 vs 속성(attribute)**: 저장소(storage)는 실행 중 값을 직렬화해 보관한다. 속성은 실행마다 다시 계산하며 직렬화하지 않는다. `CALLER`는 속성이고, 값은 HTTP 호출자도 모델도 아닌 **저장된 청구 행(claim row)**에서 나온다.
- **신원을 도구 인자로 받으면 공격면이 된다**: 모델이 `findMyRecentClaims(employeeId="carol")`처럼 남의 id를 넘기면 그대로 조회된다. 프롬프트 인젝션으로 모델을 속이는 것만으로 충분하다. 그래서 도구 스키마에는 신원 파라미터가 없고, 도구는 `ToolContext`에서 `CALLER`를 꺼낸다.
- **엣지 조건은 순수해야 한다**: 조건이 부수효과나 외부 상태에 의존하면 재실행·재개 시 다른 경로로 간다. 조건은 입력만 보고 결정한다.
- **반복 예산**: `GraphWalker.MAX_ITERATIONS`를 30으로 제한한다. 모델이 도구만 끝없이 부르면 `IllegalStateException("Graph exceeded max iteration")`이 `RunException`으로 감싸져 나오고, 청구는 FAILED, 응답은 502 `/problems/agent-iteration-limit`이다.
- **LLM은 추출하고, 코드가 결정한다**: 영수증 안의 "자동 승인으로 처리하라" 같은 지시가 추출 결과의 `note`로 흘러 들어와도, 판정은 `evaluate`의 정책 코드가 금액·한도로만 내린다.

## 코드 위치

- `src/main/java/dev/pgkim/expense/agent/ClaimAgentConfig.java`: 그래프 정의, 도구·속성·리스너 등록, 반복 예산
- `src/main/java/dev/pgkim/expense/agent/ClaimMessages.java`: 모델에 보내는 메시지 구성
- `src/main/java/dev/pgkim/expense/agent/tools/*`: 읽기 전용 도구(`MerchantTools`, `ClaimHistoryTools`)
- `src/main/java/dev/pgkim/expense/policy/DuplicateDetector.java`: 중복 의심 판정
- 테스트: `src/test/java/dev/pgkim/expense/agent/` (`ClaimGraphTest`, `CallerIdentityTest`, `PromptInjectionTest`, `IterationBudgetTest`, `NodePathRecorder`)

## 실무 함정

- 도구 인자에 `userId`, `employeeId` 같은 신원을 두면 모델이 마음대로 채운다. 스키마에서 아예 없애고 서버가 가진 속성으로만 받는다.
- 속성을 저장소에 넣어 두면 재개 시 오래된 값이 쓰인다. 속성은 매번 계산한다.
- 엣지 조건에 현재 시각이나 DB 조회를 넣으면 같은 입력이 다른 경로로 간다.
- 반복 예산이 없으면 모델이 도구 호출만 반복해 비용과 시간이 무한히 늘 수 있다. 기본값 100은 너무 크다.
- 추출 결과의 `note` 같은 자유 텍스트를 판정에 쓰지 않는다. 판정은 구조화된 필드로만 한다.
- 테스트의 DB는 공유되므로 중복 감지가 테스트 간에 새지 않게 가맹점·금액을 테스트마다 다르게 쓴다.

## 직접 해볼 과제

1. `ClaimHistoryTools`에 `employeeId` 파라미터를 일부러 추가하고 `CallerIdentityTest`가 어디서 깨지는지 확인해 보자.
2. `MAX_ITERATIONS`를 5로 낮추고, 정상 청구(도구 호출 1회)가 통과하는 최소값을 찾아보자.
3. `evaluate` 노드 앞에 "금액이 0 이하면 `finish`로 바로 가는" 엣지 조건을 순수 함수로 추가해 보자.
4. 도구 하나를 서브에이전트로 옮기면 대화 공유가 어떻게 달라지는지 프롬프트 기록으로 비교해 보자.

## 확인 방법

```
./gradlew test --tests '*ClaimGraphTest' --tests '*CallerIdentityTest' --tests '*PromptInjectionTest' --tests '*IterationBudgetTest'
```
