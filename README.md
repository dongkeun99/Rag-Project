# Rag-Project

RAG(Retrieval-Augmented Generation) 시스템을 처음부터 끝까지 직접 구축한 개인 학습 프로젝트입니다. 폴더에 문서를 넣으면, 그 문서에 근거해서만 답하고 어느 문서에서 찾았는지 출처까지 보여 줍니다.

**▶ 배포된 데모: <https://rag-zxay.onrender.com>**

개발은 **전부 로컬에서 돌아가는 파이프라인**(Ollama + Docker PostgreSQL)으로 했고, 배포는 같은 코드를 프로필만 바꿔 올렸습니다. 배포 구성도 **전부 무료 티어**입니다 — DB는 Supabase, 임베딩은 Cloudflare Workers AI, 답변은 Gemini, 호스팅은 Render입니다.

> 무료 플랜이라 15분간 요청이 없으면 서버가 잠듭니다. 첫 질문은 깨어나는 데 1분쯤 걸릴 수 있습니다.

> 구현 과정과 개선 내용은 [`dev_docs`](dev_docs/)에 단계별로 정리했습니다. → [1차 구현](dev_docs/1차_구현.md) · [2차 개선](dev_docs/2차_개선.md) · [3차 개선](dev_docs/3차_개선.md) · [4차 개선](dev_docs/4차_개선.md) · [5차 개선](dev_docs/5차_개선.md) · [6차 개선](dev_docs/6차_개선.md) · [7차 개선](dev_docs/7차_개선.md) · [8차 개선](dev_docs/8차_개선.md) · [9차 개선](dev_docs/9차_개선.md)

---

## 목차

- [주요 기능](#주요-기능)
- [왜 만들었나](#왜-만들었나)
- [RAG란](#rag란)
- [동작 구조](#동작-구조)
- [기술 스택](#기술-스택)
- [프로젝트 구조](#프로젝트-구조)
- [실행 방법](#실행-방법)
- [개발 기록](#개발-기록)

---

## 주요 기능

- **폴더 단위 문서 적재** — 지정한 폴더의 pdf · docx · pptx · html · md · txt를 한 번에 읽어 벡터 DB에 저장합니다. 적재 과정에서 이미지 링크처럼 답변에 쓸모없는 텍스트를 걷어냅니다.
- **중복 적재 방지** — 파일 내용의 해시를 비교해 새 파일과 바뀐 파일만 다시 적재합니다.
- **문서 근거 답변** — 검색된 문서 조각만 보고 답하고, 근거가 없으면 "문서에서 찾을 수 없습니다"라고 답합니다.
- **출처 표시** — 답변과 함께 근거가 된 파일명, 유사도 점수, 발췌를 보여 줍니다.
- **질의 화면** — 브라우저에서 질문하고 근거를 하나씩 넘겨 볼 수 있습니다.
- **스트리밍 답변** — 답변이 다 만들어질 때까지 기다리지 않고 생성되는 대로 글자가 나옵니다.
- **프로필로 갈아타는 배포** — 로컬은 Ollama와 Docker PostgreSQL, 배포는 Supabase에 임베딩은 Cloudflare Workers AI, 답변은 Gemini를 씁니다. 코드는 같고 설정만 다르며, **답변 제공처는 환경변수 세 개로 갈아끼웁니다.**

---

## 왜 만들었나

현재 SI 회사에서 Java, Spring, 전자정부 표준프레임워크를 사용하는 레거시 프로젝트에 투입되어 있습니다.

LLM을 애플리케이션에 붙이는 일이 늘어나고 있는데, 개념만 알고 직접 만들어본 적은 없었습니다. "RAG가 뭔지 안다"와 "RAG를 만들어봤다"는 다르다고 생각해서, 파이프라인 전체를 직접 엮어보기로 했습니다.

언어를 Java로 정한 것도 의도적입니다. RAG 예제는 대부분 Python(LangChain)으로 되어 있지만, 현재 업무 스택이 Java/Spring이라 **RAG 개념과 실무 스택을 동시에 익히는 쪽**을 택했습니다.

---

## RAG란

LLM은 학습한 시점까지의 지식만 가지고 있고, 내 회사의 내부 문서 같은 건 알지 못합니다. 그렇다고 모르는 걸 모른다고 하지도 않고 그럴듯하게 지어냅니다(할루시네이션).

RAG는 이 문제를 이렇게 해결합니다.

1. 내 문서를 미리 검색 가능한 형태로 저장해둔다
2. 질문이 들어오면 관련 있는 부분을 찾아온다
3. 찾아온 내용을 질문과 함께 LLM에게 주면서 "이것만 보고 답하라"고 시킨다

핵심은 **의미 기반 검색**입니다. 단순 키워드 매칭이 아니라, 텍스트를 벡터(숫자 배열)로 바꾼 뒤 벡터 간 거리를 계산해서 "의미가 비슷한" 문서를 찾습니다. 그래서 "임베딩이 뭔가요"라고 물어도 "임베딩"이라는 단어가 정확히 없는 문장까지 찾아올 수 있습니다.

---

## 동작 구조

```mermaid
flowchart TB
    subgraph ingest["문서 적재"]
        direction LR
        A["문서 폴더<br/>pdf · docx · pptx · html · md · txt"] --> B["Tika<br/>텍스트 추출"]
        B --> C["노이즈 정리 + 청킹<br/>제목 기준 · 250토큰"]
        C --> D["bge-m3<br/>임베딩"]
        D --> E[("PostgreSQL<br/>+ pgvector")]
    end

    subgraph ask["질의"]
        direction LR
        Q["질문"] --> F["bge-m3<br/>질문 임베딩"]
        F --> G["유사도 검색"]
        G --> H["exaone3.5<br/>답변 생성"]
        H --> R["답변 + 출처<br/>SSE로 글자 단위 전송"]
    end

    E -.-> G
```

위 그림은 로컬 프로필입니다. 임베딩과 답변 생성은 Ollama가, 벡터 저장과 검색은 Docker로 띄운 PostgreSQL(pgvector)이 맡습니다.

**배포(`prod` 프로필)도 흐름은 같고 맡는 쪽만 바뀝니다** — 임베딩은 Cloudflare의 같은 `bge-m3`, 답변은 `gemini-3.5-flash-lite`, 저장소는 Supabase PostgreSQL입니다. 임베딩 모델이 같아서 적재해 둔 벡터를 그대로 씁니다. **임베딩과 답변의 제공처가 다른 것은 의도한 것입니다** — 적재된 벡터가 `bge-m3` 1024차원에 묶여 임베딩은 바꿀 수 없고, 답변만 측정으로 골라 갈아끼웁니다.

---

## 기술 스택

| 구분        | 사용 기술                                  | 비고                        |
| ----------- | ------------------------------------------ | --------------------------- |
| 언어        | Java (Eclipse Temurin)                     | 25.0.4 LTS                  |
| 프레임워크  | Spring Boot                                | 4.1.1                       |
| AI 통합     | Spring AI                                  | 2.0.1                       |
| 문서 파싱   | Apache Tika (`spring-ai-tika-document-reader`) | pdf · docx · pptx · html 등 |
| 벡터 DB     | PostgreSQL + pgvector                      | `pgvector/pgvector:pg17`    |
| LLM 런타임  | Ollama                                     | 로컬 실행                   |
| 임베딩 모델 | `bge-m3`                                   | 1024차원, 다국어            |
| 답변 모델   | `exaone3.5:2.4b`                           | 연구/비상업 라이선스        |
| 화면        | HTML · CSS · JS                            | 정적 파일 한 장, 빌드 없음  |
| 빌드 / 실행 | Gradle / Docker Desktop (WSL2)             |                             |

배포(`prod` 프로필)에서는 모델 제공처와 DB만 바뀝니다. 코드는 같습니다.

| 구분        | 기술                                       | 비고                        |
| ----------- | ------------------------------------------ | --------------------------- |
| 호스팅      | Render (무료)                              | Dockerfile 빌드, 0.1 CPU / 512MB |
| 벡터 DB     | Supabase PostgreSQL + pgvector             | 서울 리전, 세션 풀러로 접속 |
| 임베딩 모델 | `@cf/baai/bge-m3` (Cloudflare Workers AI)  | **로컬과 같은 모델** — 적재된 벡터를 그대로 사용. 하루 10,000 뉴런 무료 |
| 답변 모델   | `gemini-3.5-flash-lite`                    | 무료 티어 15 RPM / 500 RPD. 환경변수 세 개로 교체 |
| keep-alive  | GitHub Actions + cron-job.org (무료)       | Supabase 일시정지 방지(DB 직접 질의) · Render 정지 방지 |

### 왜 이 기술인가

- **Java + Spring AI** — 업무 스택이 Java/Spring이라 RAG 개념과 실무 스택을 함께 익히려고 골랐습니다. Spring AI가 Python의 LangChain 역할을 합니다.
- **pgvector** — 별도 서비스 가입이나 API 키 없이, 벡터 검색이 결국 SQL 쿼리라는 걸 직접 확인할 수 있습니다.
- **Ollama (로컬 LLM)** — 비용이 들지 않고, 오프라인으로 동작하며, 문서가 외부로 나가지 않습니다.
- **bge-m3** — 한국어 문서 검색에서 검증된 다국어 임베딩 모델입니다.
- **exaone3.5:2.4b** — 한국어 답변 품질과 응답 속도(7.8b 약 2분 30초 → 약 20초)를 함께 보고 골랐습니다.
- **배포는 무료 티어만** — 호스팅·DB·LLM 모두 무료 한도 안에서 고르고, 한도가 실사용량을 감당하는지 숫자로 확인한 뒤 정했습니다. 로컬 프로필을 Ollama로 남긴 것도 의도적입니다 — 측정 보고서의 비교선이 `exaone3.5:2.4b`라 갈아치우면 이전 회차와 비교할 수 없습니다.

자세한 선택 이유는 [1차 구현 – 기술 선택 이유](dev_docs/1차_구현.md#기술-선택-이유), 답변 모델을 바꾼 과정은 [2차 개선 – 답변 모델과 생성 옵션](dev_docs/2차_개선.md#9-답변-모델과-생성-옵션)에 있습니다.

---

## 프로젝트 구조

```
rag
├── src/main/java/com/example/rag
│   ├── RagApplication.java
│   ├── api
│   │   └── RagController.java           # 검색 · 질의 · 적재 API
│   ├── ai                               # 배포 프로필 전용 모델 어댑터
│   │   ├── CloudflareEmbeddingModel.java  # 임베딩 (응답에 usage가 없어 직접 구현)
│   │   └── CloudflareChatStreamer.java    # 스트리밍 (Cloudflare가 숫자 조각을 JSON 숫자로 보내서 직접 구현. 그 제공처일 때만 쓰인다)
│   └── ingest
│       ├── IngestService.java           # 폴더 스캔 → 청킹 → 임베딩 → 적재
│       └── IngestedFileRepository.java  # 적재 기록 (ingested_file 테이블)
├── src/main/resources
│   ├── application.yml                  # 모델 · DB · 검색 설정 (로컬)
│   ├── application-prod.yml             # 배포 설정 (Supabase · Cloudflare 임베딩 · 답변 제공처)
│   ├── docs                             # 적재 대상 문서 (jar에 포함)
│   └── static/index.html                # 질의 화면
├── src/test/java/com/example/rag/eval   # 평가 측정 하네스 (./gradlew evalReport)
├── dev_docs                             # 단계별 개발 기록
├── Dockerfile                           # 배포 이미지 (temurin 25)
├── render.yaml                          # Render 배포 설계도 (Blueprint)
└── docker-compose.yml                   # PostgreSQL + pgvector 컨테이너
```

---

## 실행 방법

### 사전 요구사항

- JDK 25
- Docker Desktop
- Ollama
- RAM 16GB 이상 권장

### 1. 모델 다운로드

```bash
ollama pull bge-m3
ollama pull exaone3.5:2.4b
```

> 모델 저장 위치를 바꾸려면 받기 전에 `OLLAMA_MODELS` 환경변수를 설정합니다. (예: `setx OLLAMA_MODELS "D:\ollama\models"`)

### 2. 벡터 DB 실행

프로젝트 루트의 `docker-compose.yml`로 pgvector가 설치된 PostgreSQL을 띄웁니다.

```bash
docker compose up -d
docker ps   # rag-postgres가 Up 상태인지 확인
```

### 3. 문서 폴더 지정

`application.yml`의 `rag.docs-path`를 문서 폴더로 바꾸고, 그 폴더에 pdf · docx · pptx · html · md · txt 파일을 넣습니다.

> 경로에 접두가 없으면 파일시스템으로, `classpath:`를 붙이면 jar 안에서 읽습니다. 저장소에 들어 있는 가이드 문서 54개를 그대로 쓰려면 `classpath:docs`로 두면 됩니다. 배포 프로필이 이 값을 씁니다.

### 4. 애플리케이션 실행

```bash
./gradlew bootRun
```

### 5. 사용

브라우저에서 `http://localhost:8080`에 접속해 아래쪽 **적재된 문서**를 펼치고 **새 문서 읽기**를 누른 뒤 질문합니다.

API로 직접 호출할 수도 있습니다. 엔드포인트는 여섯 개입니다 — `POST /api/ask` · `POST /api/search` · `GET /api/ask/stream` · `POST /api/ingest` · `GET /api/ingested` · `GET /api/config`. 요청·응답 형식은 [2차 개선 – API](dev_docs/2차_개선.md#7-api)에, 스트리밍 엔드포인트는 나중에 추가돼 [6차 개선](dev_docs/6차_개선.md)에 있습니다.

```bash
# 새 문서·바뀐 문서 적재 (전부 다시 적재하려면 ?force=true)
curl -X POST "http://localhost:8080/api/ingest"

# 질문
curl -X POST "http://localhost:8080/api/ask" \
  -H "Content-Type: application/json" \
  -d '{"question": "실행환경의 다섯 가지 서비스 그룹이 뭔가요?"}'

# 질문 (스트리밍) — 화면이 쓰는 경로. 답변이 생성되는 대로 흘러나옵니다
curl -N "http://localhost:8080/api/ask/stream?question=Integration%20서비스의%20목적은%20무엇인가요?"
```

> 첫 요청은 모델을 메모리에 올리느라 시간이 더 걸립니다. 적재는 청크마다 임베딩을 계산하므로 문서가 많으면 오래 걸리고, 한 번 적재한 뒤에는 바뀐 파일만 다시 처리합니다.

> **답변에 1~2분 걸리는 것이 정상입니다.** GPU 없이 CPU로만 추론하기 때문이고, 시간의 대부분은 생성이 아니라 **모델이 문서 조각을 읽는 단계(prefill)** 입니다. 단계별 실측은 [7차 개선](dev_docs/7차_개선.md)에 있습니다.

### 실행 전 체크리스트

하나라도 빠지면 연결 오류가 납니다.

- [ ] Docker Desktop 실행
- [ ] `docker ps`로 `rag-postgres` Up 상태 확인
- [ ] Ollama 실행
- [ ] 애플리케이션 실행

### 배포 프로필로 실행하기

Docker도 Ollama도 필요 없습니다. 외부 DB와 LLM을 쓰기 때문입니다.

1. 프로젝트 루트에 `.env`를 만들고 `.env.example`의 다섯 값을 채웁니다 — `DB_URL`,
   `DB_USERNAME`(`postgres.<project-ref>` 형식), `DB_PASSWORD`, `CF_ACCOUNT_ID`, `CF_API_TOKEN`
2. 답변 제공처를 Gemini 등으로 바꾸려면 `CHAT_BASE_URL`·`CHAT_API_KEY`·`CHAT_MODEL`을
   **셋 다 함께** 채웁니다. 비워 두면 임베딩과 같은 Cloudflare Workers AI를 씁니다.
3. `SPRING_PROFILES_ACTIVE=prod`로 실행합니다. 비밀값은 `application-prod.yml`의
   `spring.config.import`가 `.env`에서 읽습니다.

기동 로그에서 네 줄을 확인합니다. **활성 프로필 줄만 보고 판단하면 안 됩니다** — jar가 낡으면
프로필은 `prod`인데 문서 위치가 로컬 경로로 찍힙니다.

```
The following 1 profile is active: "prod"
답변 제공처: host=generativelanguage.googleapis.com, model=gemini-3.5-flash-lite, maxTokens=400
Cloudflare 임베딩 사용: model=@cf/baai/bge-m3, dimensions=1024
문서 위치: classpath:docs
```

호스팅에 올릴 때는 `.env` 대신 대시보드 환경변수를 씁니다. OS 환경변수가 `.env`보다 우선하므로
설정 파일은 그대로 두면 됩니다. Render는 저장소의 `render.yaml`을 읽어 서비스를 만듭니다.

---

## 개발 기록

| 단계                              | 한 일                                                                                     |
| --------------------------------- | ----------------------------------------------------------------------------------------- |
| [1차 구현](dev_docs/1차_구현.md) | 텍스트 파일 하나로 적재 → 검색 → 답변 파이프라인을 처음 연결하고, 할루시네이션 방지를 검증 |
| [2차 개선](dev_docs/2차_개선.md) | 폴더 단위 적재, 중복 적재 방지, 출처 표시, 검색 임계값, 질의 화면 추가, 답변 모델 교체     |
| [3차 개선](dev_docs/3차_개선.md) | 실제 표준프레임워크 문서 적재, 제목 기준 청킹, 고정 질문 10개로 측정 체계 도입, 화면 보강 |
| [4차 개선](dev_docs/4차_개선.md) | 공통컴포넌트·개발환경 문서 30개 적재, 유사도 임계값 상향, 문서 목록 페이징과 근거 모달 보강 |
| [5차 개선](dev_docs/5차_개선.md) | 평가 측정 자동화(`evalReport`), 기준선 측정, 인용 번호·우선순위 기록 정정 |
| [6차 개선](dev_docs/6차_개선.md) | SSE 스트리밍 답변, 화면의 중복 검색 제거 |
| [7차 개선](dev_docs/7차_개선.md) | 답변 지연을 prefill/decode로 분해해 측정, 적재 시 이미지 링크·외톨이 목록 번호 제거, `num-predict` 400 |
| [8차 개선](dev_docs/8차_개선.md) | Render 무료 플랜 배포(Supabase · Cloudflare Workers AI), keep-alive 크론, 답변 모델 교체를 12문항으로 확정, 스트리밍이 숫자에서 끊기던 버그 수정 |
| [9차 개선](dev_docs/9차_개선.md) | 답변 제공처 설정을 임베딩에서 분리(`rag.chat.*`), Gemini 무료 티어 실측 — `3.8-flash`는 용량 부족으로 탈락, `3.5-flash-lite`가 3·8번 회복 |
| [10차 개선](dev_docs/10차_개선.md) | 무응답이던 배포를 진단해 복구(keep-alive 크론 재발 → Supabase 일시정지), `gemini-3.5-flash-lite`를 3회 라운드로 확정(12문항 중 10문항)하고 **배포 답변 모델을 교체** |
| [11차 개선](dev_docs/11차_개선.md) | 배포 스트리밍을 Spring AI로 되돌리고(Gemini는 규격을 지킨다) 손으로 붙인 어댑터는 Cloudflare 전용으로 좁힘, keep-alive를 GitHub Actions로 이중화해 **DB 생존을 앱과 분리** |

| [12차 개선](dev_docs/12차_개선.md) | 모델 여덟이 실패했던 10번(틀린 전제 교정)을 시스템 프롬프트 한 줄로 해결 — 12문항 중 **11문항**, 퇴행 0건. 7번은 규칙 셋과 top-k 상향까지 네 번 시도해 알려진 한계로 닫음 |

각 문서에 구현 과정, 트러블슈팅, 실행 결과, 배운 점을 정리했습니다.

답변 품질은 고정 질문 12개로 잽니다. 질문과 재는 방법은 [평가 질문](dev_docs/평가_질문.md)에, 측정 결과는 날짜별로 나눠 두었습니다.

| 날짜 | 회차 | 무엇을 쟀나 |
| --- | --- | --- |
| [2026-09-25](dev_docs/질문_측정결과_0925.md) | 1~5차 | 전제 교정 규칙, top-k 5→8, 조각 순서 뒤집기 |
| [2026-09-26](dev_docs/질문_측정결과_0926.md) | 6~7차 | 공통컴포넌트·개발환경 30개 적재, 임계값 0.40→0.50 |
| 2026-10-03 | 기준선 | 측정 자동화 후 첫 측정. 보고서는 [`dev_docs/측정_원자료/`](dev_docs/측정_원자료/)에 쌓입니다 → [5차 개선](dev_docs/5차_개선.md) |
| 2026-10-10 | 이미지링크제거 | 이미지 링크 제거 후 퇴행 확인. 10번이 5개 → 8개 나열로 바뀜 → [7차 개선](dev_docs/7차_개선.md) |
| 2026-10-25 | 모델 교체 | 교체 전·후와 인용 강제까지 네 라운드를 같은 날 연속 측정. 11번 할루시네이션이 0/3 → 3/3 → [8차 개선](dev_docs/8차_개선.md) |

---

## 라이선스

개인 학습 목적의 프로젝트입니다. 로컬 프로필의 답변 모델 EXAONE 3.5는 연구/비상업 목적 라이선스이므로, 상업적으로 쓰려면 답변 모델을 바꿔야 합니다. 배포 프로필은 Gemini(`gemini-3.5-flash-lite`) 무료 티어를 쓰며, 무료 티어는 요청을 Google 제품 개선에 사용합니다.
