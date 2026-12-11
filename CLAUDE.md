# 프로젝트 가이드라인 (CLAUDE.md)

## 1. 프로젝트 개요 및 기술 스택

- **목적**: 전자정부 표준프레임워크 문서에 답하는 개인 RAG 챗봇. 문서 적재 → 검색 → 답변(SSE 스트리밍) → 웹 화면까지 돌아간다. 회사 스택(Java·Spring)을 함께 익히는 학습 프로젝트다. **최종 목표였던 호스팅 배포는 2026-10-25에 끝났다** — <https://rag-zxay.onrender.com> (Render 무료 플랜). 로컬 프로필은 전부 로컬에서 돌고, 배포 프로필(`prod`)은 관리형 DB와 외부 API를 쓴다. 남은 일은 급하지 않은 품질 개선뿐이고 목록은 `project_status.md`에 있다.
- **백엔드**: Java 25 (Temurin), Spring Boot 4.1.1, Spring AI 2.0.1, Spring WebMVC, JdbcTemplate (JPA 없음)
- **프론트엔드**: `src/main/resources/static/index.html` 한 장 (HTML·CSS·JS, 빌드 없음)
- **데이터베이스**: PostgreSQL + pgvector. 로컬은 Docker 컨테이너 `rag-postgres`(PG 17), 배포는 Supabase(PG 17, 세션 풀러로 접속)
  - `vector_store`: 청크와 임베딩 (`vector(1024)`, HNSW 코사인). 로컬은 Spring AI가 자동 생성하고, 배포는 `initialize-schema: false`라 스키마를 미리 만들어 둔다
  - `ingested_file`: 파일별 해시·청크 수 기록. `IngestedFileRepository`가 기동 시 생성
- **LLM**
  - 로컬: Ollama. 임베딩 `bge-m3` (1024차원), 답변 `exaone3.5:2.4b` (연구/비상업 라이선스)
  - 배포(`prod`): **임베딩과 답변의 제공처가 다르다.** 임베딩은 Cloudflare Workers AI `@cf/baai/bge-m3` (로컬과 같은 모델이라 적재된 벡터를 그대로 쓴다. 적재된 819청크가 1024차원에 묶여 **제공처를 바꿀 수 없다**), 답변은 **Gemini `gemini-3.5-flash-lite`** (OpenAI 호환 엔드포인트, 무료 티어)
    - **2026-11-29에 Gemini로 갈아탔다.** 11-28 라운드에서 12문항 중 10문항으로 직전 모델 `@cf/meta/llama-3.3-70b-instruct-fp8-fast`(8문항)를 넘겼다 — llama가 깨뜨렸던 3·8번이 돌아오고 11번 할루시네이션을 지켰다. 근거는 `dev_docs/10차_개선.md`, 직전 라운드 비교는 `dev_docs/8차_개선.md` §6.
    - **Render 대시보드의 `CHAT_BASE_URL`·`CHAT_API_KEY`·`CHAT_MODEL` 세 환경변수가 이 전환의 전부다.** 코드는 그대로고, 세 변수를 지우면 기본값인 Cloudflare `llama-3.3-70b`로 되돌아간다. `render.yaml`에는 세 키가 `sync: false`로만 선언돼 있다(값은 대시보드).
  - **스트리밍 경로는 제공처로 갈린다**(2026-12-11, `dev_docs/11차_개선.md`). 제공처 호스트가 `api.cloudflare.com`이면 `CloudflareChatStreamer`가 직접 읽고, 그 밖이면 Spring AI가 맡는다. 판정은 그 클래스의 `handles()`가 기동 때 한 번 하고, **기동 로그의 `스트리밍 경로:` 한 줄로 확인한다.** 임베딩은 제공처와 무관하게 `CloudflareEmbeddingModel`이 직접 호출한다(응답에 `usage`가 없어 공식 SDK가 거부한다). 비스트리밍(`/api/ask`)은 어느 제공처든 Spring AI다.
    - **지금 배포(Gemini)는 Spring AI 경로로 돈다.** 같은 질문("1부터 12까지 숫자만 나열")으로 양쪽 원시 SSE를 받아 비교한 결과다 — Cloudflare는 `"content":1`, `:4`, `:7`, `:10`처럼 **숫자로** 보내 공식 OpenAI SDK가 죽지만(2026-12-11 재확인, 10월과 같다), Gemini는 숫자만 든 조각도 `"content":"1\n2\n3…"` 문자열로 보낸다. 비표준 필드(`extra_content.google.thought_signature`)와 `stream_options.include_usage`도 문제가 없었다.
    - **그래서 클래스를 지우지 않았고 이름도 그대로다.** `CHAT_*` 세 변수를 지우면 기본값인 Cloudflare로 돌아가고 거기서는 Spring AI 스트리밍이 그대로 깨지므로, 이 어댑터가 그 롤백 경로를 받친다. 이름은 진짜 Cloudflare 전용이 되면서 다시 맞아졌다. **새 제공처를 붙일 때는 먼저 Spring AI 스트리밍으로 재 보고, 깨질 때만 `RAW_READ_HOST`에 호스트를 더한다.**
    - **Gemini는 답변을 2~3조각에 다 보내서 글자가 흘러나오는 체감은 거의 없다**(Cloudflare는 같은 질문에 14조각). 전체가 1~2초라 문제는 아니다.
- **호스팅**: Render 무료 플랜(0.1 CPU / 512MB, Singapore). `Dockerfile`로 빌드하고 구성은 `render.yaml`(Blueprint)에 있다. 15분 무트래픽이면 정지하고 재기동에 1분쯤 걸린다. **Supabase 무료는 7일 저활동이면 일시정지되므로** keep-alive를 두 겹으로 둔다 — ① `.github/workflows/keep-alive.yml`이 하루 네 번(10:23·16:23·22:23·04:23 KST) **Supabase에 직접 질의**하고 이어서 Render를 깨운다(생존 담당), ② cron-job.org가 `/api/ingested`를 09~23시 10분 간격으로 때린다(체감 담당). **치명적인 쪽은 DB 하나다** — Supabase 공식 문서의 판정 기준이 "user database activity"이고, 앱이 자는 비용은 콜드 스타트 60초뿐이다. ②는 세 번 자동으로 꺼진 전례가 있어(기동 51초 > 타임아웃 30초) 거기에만 의존하지 않는다. 근거는 `dev_docs/11차_개선.md`.
- **빌드 도구**: Gradle Wrapper (`gradlew`)
- **문서**
  - `README.md`: 프로젝트 개요, 기술 스택, 실행 방법만 담는다
  - `dev_docs/`: 단계별 개발 기록 (`1차_구현.md` ~ `12차_개선.md`). 평가 질문과 측정 방법은 `평가_질문.md`, 자동 측정 보고서는 `측정_원자료/`에 쌓인다
  - `project_status.md`: 현재 상태와 할 일. 로컬 전용 문서

## 2. 개발 및 검증 명령어

코드를 수정한 뒤에는 아래 명령어로 직접 확인한다. PowerShell에서는 `./gradlew` 대신 `.\gradlew.bat`을 쓴다.

- **컴파일**: `./gradlew compileJava` — DB·Ollama 없이 돌아간다. 코드 수정 후 최소한 이것은 통과시킨다.
- **테스트**: `./gradlew test` — `contextLoads`가 DB에 연결하므로 `rag-postgres`가 떠 있어야 한다.
- **평가 측정**: `./gradlew evalReport` — 평가 질문 12개를 3회씩 재서 `dev_docs/측정_원자료/`에 보고서를 쓴다. 떠 있는 앱과 Ollama가 필요하고 30분 이상 걸린다. `-Prounds=1 -Ponly=2,11`로 일부만 빨리 볼 수 있다. 외부 제공처를 겨눌 때는 `-Pdelay=3`으로 답변 호출 사이를 벌린다 — 응답이 2초대라 그냥 돌리면 분당 30건이 나가 RPM 한도에 걸린다(기본값 0은 연달아 쏜다. `gemini-3.5-flash-lite`는 15 RPM / 250,000 TPM / 500 RPD). `@Tag("eval")`이라 `./gradlew test`에서는 제외된다. 재는 방법과 판정 기준은 `dev_docs/평가_질문.md`의 "자동 측정"에 있다. 질문 세트는 `dev_docs/평가질문.yml`이고, 질문을 바꿀 때는 `평가_질문.md`와 함께 고친다.
- **로컬 서버 실행**: `./gradlew bootRun` (사용자는 IntelliJ에서 `RagApplication`을 실행한다)
  - 기동 로그에서 `Started RagApplication`과 `청킹 설정: chunkSize=250 토큰, minChunkSizeChars=120`을 확인한다.
  - 화면: `http://localhost:8080/`
- **배포 프로필로 실행**: `SPRING_PROFILES_ACTIVE=prod`만 주면 된다. 비밀값은 프로젝트 루트의 `.env`에서 읽는다 — `application-prod.yml`의 `spring.config.import: optional:file:./.env[.properties]`가 처리하므로 플러그인이나 의존성이 필요 없다. OS 환경변수가 `.env`보다 우선하므로 호스팅에서는 대시보드 값이 덮는다.
  - 기동 로그에서 `profile is active: "prod"`, `답변 제공처: host=…, model=…`, `Cloudflare 임베딩 사용`, `문서 위치: classpath:docs` 네 줄을 확인한다. 활성 프로필 로그만 보고 적용됐다고 판단하면 안 된다(jar가 낡으면 조용히 기본값으로 돈다).
  - **답변 제공처는 `.env`의 `CHAT_BASE_URL`·`CHAT_API_KEY`·`CHAT_MODEL` 세 줄로 갈아끼운다**(없으면 Cloudflare). 임베딩은 영향을 받지 않는다 — 적재된 819청크가 `bge-m3` 1024차원에 묶여 제공처가 고정이다. **셋은 반드시 같이 바꾼다**(하나만 바꾸면 남의 제공처에 Cloudflare 토큰이나 모델 이름이 날아간다). 빈 값으로 두면 안 되고 줄을 주석 처리한다 — placeholder 기본값은 키가 없을 때만 걸린다. 근거와 실측은 `dev_docs/9차_개선.md`.
  - **포트를 나눠 띄우면 IntelliJ 앱을 건드리지 않아도 된다.** `server.port: ${PORT:8080}`이라 `PORT=8081 SPRING_PROFILES_ACTIVE=prod java -jar build/libs/*.jar`로 prod를, `PORT=8082 java -jar ...`로 로컬 프로필을 따로 띄울 수 있다. 측정도 `-PbaseUrl=http://localhost:8081`로 겨눈다.
- **배포 이미지 확인**: `docker build -t rag-prod:test .` 로 만들고, 무료 인스턴스와 같은 제약으로 돌려 본다 — `docker run --memory 512m --cpus 0.1 -p 18080:8080 --env-file .env -e PORT=8080 rag-prod:test`. 2026-10-25 실측은 기동 118.7초, 메모리 246MB, 따뜻해진 뒤 검색 739~771ms였다(Render 실기동은 51.4초).
- **배포**: `main`에 푸시하면 Render가 자동으로 재배포한다. `render.yaml`의 `buildFilter`가 `src/main/**`·빌드 파일·`Dockerfile`·`render.yaml` 변경에만 반응하므로 **문서만 고친 푸시는 배포를 띄우지 않는다.** 적재 대상 문서(`src/main/resources/docs`)는 `src/main/**`에 들어 있어 정상적으로 배포된다.
- **인프라 확인**
  - DB: `docker ps`로 `rag-postgres`가 Up인지 확인. 꺼져 있으면 프로젝트 루트에서 `docker compose up -d`
    - `docker-compose.yml`의 `name: rag-project`는 지우지 않는다. 이 값이 기존 데이터 볼륨(`rag-project_pgdata`)의 이름을 정하므로, 바뀌면 빈 DB가 새로 만들어진다.
  - Ollama: `ollama list`
- **API 확인**: 검색 품질은 LLM을 거치기 전에 `/api/search`로 먼저 본다.

  ```bash
  curl -X POST http://localhost:8080/api/search -H "Content-Type: application/json" -d '{"question": "실행환경의 다섯 가지 서비스 그룹이 뭔가요?"}'
  ```

  PowerShell의 `curl`은 `Invoke-WebRequest` 별칭이라 한글이 깨진다. `curl.exe`를 쓰고 JSON은 작은따옴표로 감싼다.
- **DB 확인**:

  ```bash
  docker exec rag-postgres psql -U raguser -d ragdb -tAc "SELECT metadata->>'source', count(*) FROM vector_store GROUP BY 1;"
  ```

### 설정을 바꿀 때 필요한 조치

| 바꾸는 값 | 필요한 조치 |
| --- | --- |
| `rag.chunk-size`, `rag.min-chunk-size-chars` | 재시작 후 `/api/ingest?force=true` (해시가 같아 일반 적재는 전부 SKIPPED) |
| `rag.similarity-threshold`, `rag.top-k` | 재시작만 (조회 시점에 적용) |
| 답변 모델, LLM 옵션, 시스템 프롬프트 | 재시작만 |
| 답변 제공처 (`CHAT_BASE_URL`·`CHAT_API_KEY`·`CHAT_MODEL`) | 재시작만. 셋을 같이 바꾸고 기동 로그의 `답변 제공처:`·`스트리밍 경로:` 두 줄로 확인한다 (스트리밍 경로는 호스트로 갈린다) |
| `rag.cite-sources` (답변에 `[1]` 인용 번호) | 재시작만. 지금은 양쪽 프로필 다 `false`다 — 사용자가 2차에서 빼 달라고 한 규칙이다. ("켜면 스트리밍이 끊긴다"는 이유는 Cloudflare 전용이고, Gemini에서는 인용 번호가 그대로 흐른다 — 11차) |
| `rag.correct-premise` (틀린 전제 교정) | 재시작만. **배포는 `true`, 로컬은 `false`다** — 2026-12-11 측정으로 켰다(10번 3/3, 전체 11/12, 퇴행 0건). exaone3.5:2.4b에서는 듣지 않고 로컬은 비교선이라 끈다. 근거는 `dev_docs/12차_개선.md` |
| 문서 폴더 파일 추가·수정 | `/api/ingest` 또는 화면의 "새 문서 읽기" |
| 임베딩 모델 | 벡터 차원이 바뀔 수 있어 전체 재적재 |

## 3. 코딩 컨벤션 및 아키텍처 스타일

- **패키지**: `api`는 컨트롤러와 요청·응답 타입, `ingest`는 문서 적재와 적재 기록, `ai`는 모델 제공처 어댑터(`CloudflareEmbeddingModel`·`CloudflareChatStreamer`, 둘 다 `@Profile("prod")`). 새 코드는 역할에 맞는 패키지에 둔다.
  - **제공처 어댑터를 손으로 붙이는 기준**: Spring AI로 안 되는 것이 확인됐을 때만이다. 두 번 다 "응답 규격이 OpenAI 표준과 미묘하게 달라 공식 SDK가 거부"가 이유였고, 각 클래스 주석에 그 증거(실제 응답 값)를 남겼다. 새로 붙일 때도 같은 증거를 남긴다.
  - **어댑터는 필요한 제공처에만 걸리게 둔다.** 제공처가 바뀌면 붙인 이유도 다시 재고, 이유가 없는 제공처는 Spring AI로 보낸다(`CloudflareChatStreamer.handles()`가 그 예다). 폴백 기본값이 남아 있으면 클래스를 지우지 말고 범위만 좁힌다 — 근거는 `dev_docs/11차_개선.md`.
- **의존성 주입**: 생성자 주입만 쓴다. 필드 `@Autowired`와 Lombok은 쓰지 않는다.
- **설정값**: 튜닝할 수 있는 값은 코드에 고정하지 말고 `application.yml`의 `rag:` 블록으로 빼서 `@Value("${rag.xxx:기본값}")`으로 생성자에서 받는다.
  - `rag:` 블록은 `spring:`과 같은 최상위 높이에 둔다. `spring.ai.ollama.chat.options` 안의 `top-k`는 LLM 샘플링 값이지 검색 개수가 아니다.
  - 파일 경로는 `D:/dev/rag-docs`처럼 `/`로 쓴다.
- **요청·응답 타입**: `record`로 만들고, 그 타입을 쓰는 클래스 안에 중첩해서 정의한다.
- **DB 접근**: `JdbcTemplate`과 텍스트 블록 SQL을 쓴다. 청크 저장·검색·삭제는 SQL이 아니라 `VectorStore` API로 한다.
- **주석과 로그**: 주석은 한국어로, "무엇을·왜"를 짧게 쓴다. 튜닝값에는 그 값을 고른 이유를 남긴다. 로그는 SLF4J, 한국어 메시지, `{}` 자리표시자를 쓴다.
- **들여쓰기**: 4칸 공백. Spring Initializr가 만든 `RagApplication.java`, `RagApplicationTests.java`는 탭이므로 그대로 둔다.
- **웹 화면**: `index.html` 한 파일을 유지하고 프레임워크나 빌드 도구를 붙이지 않는다. 색은 `:root`의 CSS 변수를 쓴다. 답변과 근거를 화면에 넣을 때는 반드시 HTML 이스케이프를 한다(XSS 방지).
- **RAG 튜닝 원칙**
  - 시스템 프롬프트는 "문서 조각으로 답하라"를 맨 앞에, "문서에서 찾을 수 없습니다"는 맨 뒤에 둔다. 작은 모델은 앞의 지시를 먼저 따르므로 규칙 수는 최소로 유지한다.
    - **규칙 수는 모델에 딸린 값이다.** `exaone3.5:2.4b`에서 듣지 않은 규칙이 Gemini에서는 들었다(`rag.correct-premise`, 12차). 규칙을 스위치로 넣고 프로필별로 갈라 두면 로컬 비교선을 깨지 않고 켤 수 있다.
    - **같은 규칙의 문구 차이가 판정을 가른다.** "전제를 바로잡고"는 0/3, "무엇이 맞는지 밝혀 바로잡은 뒤"는 3/3이었다. 문구도 측정해서 고르고, **평가 질문의 모양에 맞추지 않는다**(세트에만 듣는 규칙이 된다).
  - 임계값은 주제가 다른 질문을, 프롬프트는 주제는 맞지만 답이 없는 질문을 막는다. 둘 다 유지한다.
  - 튜닝값은 감이 아니라 측정한 숫자(점수, 순위, 응답 시간)로 정하고, 그 근거를 `dev_docs`에 기록한다.
  - 느려도 정답 조각을 앞에 두고 못 찾는 모델은 쓰지 않는다.

## 4. Git 커밋 규칙

Conventional Commits 형식에 한국어 메시지를 쓴다.

- `feat:` 새로운 기능 추가
- `fix:` 버그 수정
- `docs:` 문서 수정
- `refactor:` 동작을 바꾸지 않는 구조 개선
- `style:` 코드 의미에 영향을 주지 않는 스타일 변경 (포맷팅 등)
- `chore:` 빌드 설정, 의존성 등 기타 작업
- 예시: `feat: SSE 스트리밍 답변 엔드포인트 추가`

개인 프로젝트라 `main` 브랜치에 바로 커밋한다. 커밋과 푸시는 사용자가 요청할 때만 한다.

## 5. 문서 작성 규칙

- `README.md`는 프로젝트가 무엇인지, 왜 만들었는지, 기술 스택, 실행 방법만 담는다. 구현 과정이나 개선 내용을 README에 쌓지 않는다.
- 작업 기록은 `dev_docs/`에 단계별 파일로 추가한다. 파일명은 `N차_구현.md`, `N차_개선.md`, `N차_수정.md` 중 작업 성격에 맞게 정한다.
- 새 기록 문서를 추가하면 README의 "개발 기록" 표와 문서 상단의 이동 링크(`README · 1차 구현 · 2차 개선 …`)를 함께 갱신한다.

## 6. 절대 주의 사항 (제약 조건)

- 실제 비밀번호나 API 키(배포 시 외부 LLM 키 등)를 `application.yml`이나 코드에 직접 쓰지 않는다. DB 계정처럼 `${DB_PASSWORD:기본값}` 형태의 환경변수로 받고, `.env` 같은 파일은 Git에 올리지 않는다.
- `project_status.md`는 로컬 전용 문서이므로 커밋하지 않는다.
- `build.gradle`에 새 의존성을 추가해야 할 때는 먼저 사용자에게 동의를 구한다.
- 임베딩 모델이나 `dimensions: 1024`는 사용자 동의 없이 바꾸지 않는다. 벡터 차원이 바뀌면 적재된 데이터 전체를 다시 만들어야 한다.
- 적재된 데이터를 지우는 작업(`DELETE FROM vector_store`, `docker compose down -v` 등)은 먼저 사용자에게 확인받는다.
- **외부 서비스는 무료 플랜만 쓴다.** 어떤 사이트·서비스든 유료 플랜, 크레딧 충전, 유료 애드온은 쓰지 않는다.
  - 서비스를 고를 때 무료로 되는 길을 **가장 먼저** 찾는다. 유료안을 기본값으로 꺼내지 않는다.
  - 무료 티어의 **구체적 한도**(일일 호출 수, 토큰 수 등)를 공식 문서에서 확인하고, 그 한도가 이 프로젝트의 실사용량을 감당하는지 숫자로 따진 뒤 고른다. 무료 티어에서 빠지는 기능이 프로젝트에 필요한지도 함께 본다.
  - 무료로 되는지는 추정하지 말고 실제로 호출해 확인한다. 무료 플랜의 제약(요청 로깅·학습 이용 등)은 숨기지 않고 함께 알린다.
  - 유료가 불가피하다고 판단되면 진행하지 말고 멈춘다. 유료라는 사실과 금액을 명시해 사용자에게 먼저 묻는다.
  - 현재 구성은 전부 무료다 — 호스팅은 Render 무료 플랜(월 750 인스턴스 시간/워크스페이스), DB는 Supabase 무료 티어, **답변은 Gemini 무료 티어(`gemini-3.5-flash-lite`: 15 RPM / 250,000 TPM / 500 RPD)**, **임베딩은 Cloudflare Workers AI(하루 10,000 뉴런)**, keep-alive는 GitHub Actions(public 레포라 무료)와 cron-job.org 두 겹이다. OpenRouter도 검토했으나 무료 모델이 하루 50건이고 공용 풀 혼잡(429)이 잦아 쓰지 않는다.
    - **Gemini 무료 티어는 요청을 Google 제품 개선에 쓴다.** 공개된 표준프레임워크 문서라 문제는 없지만 알고 쓴다. 한도는 키가 아니라 **프로젝트 단위**이고, 결제 계정이 붙은 프로젝트로 키를 만들면 즉시 유료 등급이 되므로 **결제 없는 프로젝트의 키만 쓴다**.
    - keep-alive는 `/api/ingested`(DB 조회)와 Supabase 직접 질의만 하므로 **Gemini RPD도 뉴런도 쓰지 않는다.** 하루 500건은 전부 사람 질문용이다.
    - GitHub Actions 워크플로의 시크릿 셋은 `SUPABASE_DB_HOST`·`SUPABASE_DB_USER`·`SUPABASE_DB_PASSWORD`다(값은 `.env`의 `DB_URL` 호스트·`DB_USERNAME`·`DB_PASSWORD`). **public 레포의 예정 워크플로는 60일간 레포 활동이 없으면 자동 비활성화**되므로(GitHub 공식 문서) 그때는 커밋 한 번으로 되살린다.
  - 탈락시킨 호스팅과 이유는 `dev_docs/8차_개선.md` §3에 있다 — Koyeb(신규 무료 종료)·Fly.io(무료 폐지)·Hugging Face Docker Spaces(유료 필요)·Azure F1(하루 CPU 60분), Cloud Run과 Azure Container Apps는 한도는 넉넉하나 카드가 필요하다.
  - **측정 한 라운드는 답변 33콜**이다(11문제 × 3회. 12문항 중 9번은 0조각이라 LLM을 안 탄다).
    - **지금은 답변이 Gemini라 뉴런을 쓰지 않는다.** 33콜은 **RPD 500의 6.6%**이고, `-Pdelay=3`이면 분당 12건으로 **RPM 15의 80%**다. 걸리는 것은 RPM 하나뿐이다. 뉴런은 질문 임베딩(검색 12 + 답변 33)에만 쓴다.
    - **`CHAT_*`을 지워 Cloudflare로 되돌린 상태라면 한 라운드가 약 3,200뉴런**이고(llama-3.3-70b 기준 질문당 약 97뉴런) 하루 세 라운드까지다.
