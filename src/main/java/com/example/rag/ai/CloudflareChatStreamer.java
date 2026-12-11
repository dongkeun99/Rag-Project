package com.example.rag.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Cloudflare Workers AI의 채팅 스트리밍을 직접 읽는다.
 *
 * Spring AI의 스트리밍을 쓰지 못해 손으로 붙였다. 이유는 하나다 — <b>Cloudflare는 조각이
 * 숫자 하나일 때 {@code content}를 JSON 문자열이 아니라 숫자로 보낸다.</b> 직접 호출해
 * 받은 값이 {@code "content":1}, {@code "content":"\n"}, {@code "content":"2\n3"},
 * {@code "content":4}였다. 다른 글자가 섞이면({@code "j 2"}) 문자열로 온다.
 * Spring AI 2.0이 쓰는 공식 OpenAI Java SDK는 {@code content}를 문자열로만 받으므로
 * {@code `content` is invalid, received 2}로 죽고 답변이 중간에서 잘린다.
 * 여기서는 {@code JsonNode.asString()}으로 읽어 숫자든 문자열이든 그대로 받는다.
 *
 * 비스트리밍(/api/ask)은 전문을 한 번에 받아 이 문제가 없으므로 Spring AI가 그대로 맡는다.
 * 로컬 프로필도 해당 없다(Ollama는 Spring AI 자체 클라이언트를 쓴다). 그래서 @Profile("prod")다.
 *
 * 제공처·모델·온도·길이 상한을 모두 비스트리밍 경로와 같은 키에서 읽는다 — 제공처는
 * {@code rag.chat.*}, 나머지는 {@code spring.ai.openai.chat.options}다. 값을 여기에 따로
 * 두면 비스트리밍 경로와 어긋나서, 화면과 측정이 다른 설정으로 도는 사고가 난다.
 *
 * <b>쓰이는 제공처는 {@link #RAW_READ_HOST} 하나다.</b> 제공처가 그 호스트가 아니면
 * {@link #handles()}가 false를 돌려주고 스트리밍은 Spring AI가 맡는다 — 손으로 붙인
 * 어댑터는 Spring AI로 안 되는 것이 확인된 제공처에만 쓴다(CLAUDE.md §3).
 * 판정이 false여도 이 bean은 만들어진다. 기동 로그의 "답변 제공처:" 한 줄을 이 클래스가
 * 계속 찍어야 해서다(제공처·모델 확인용이고 CLAUDE.md가 그 줄을 점검 항목으로 적어 뒀다).
 *
 * <b>2026-12-11에 양쪽을 다시 실측했다.</b> 같은 질문("1부터 12까지 숫자만 나열")으로
 * 두 제공처의 원시 SSE를 받아 비교했다.
 * <ul>
 *   <li>Cloudflare {@code llama-3.3-70b}: {@code "content":1}, {@code :4}, {@code :7},
 *       {@code :10} — 10월과 같다. <b>고쳐지지 않았다.</b></li>
 *   <li>Gemini {@code gemini-3.5-flash-lite}: {@code "content":"1\n2\n3\n4\n5\n6\n7\n8"} —
 *       숫자만 든 조각도 문자열이다. {@code stream_options.include_usage}도 받아 주고,
 *       마지막 조각의 비표준 필드({@code extra_content.google.thought_signature})는
 *       공식 SDK가 그냥 무시했다.</li>
 * </ul>
 * 그래서 Gemini는 Spring AI 경로로 돌린다. 실제 {@code /api/ask/stream}으로 확인했다 —
 * sources → delta 3개 → done, 답은 정확하고 인용 번호({@code [2]})도 잘리지 않았다.
 * 새 제공처를 붙일 때는 먼저 Spring AI 스트리밍으로 재 보고, 깨질 때만
 * {@link #RAW_READ_HOST} 쪽에 호스트를 더한다. 근거는 dev_docs/11차_개선.md.
 */
@Component
@Profile("prod")
public class CloudflareChatStreamer {

    private static final Logger log = LoggerFactory.getLogger(CloudflareChatStreamer.class);

    /** OpenAI 호환 스트림의 종료 표시. */
    private static final String DONE = "[DONE]";

    /**
     * 직접 읽어야 하는 제공처의 호스트. 지금은 Cloudflare 하나다.
     * 이유는 클래스 주석에 있다 — 숫자 조각의 content를 JSON 숫자로 보낸다.
     */
    private static final String RAW_READ_HOST = "api.cloudflare.com";

    private final RestClient client;
    private final ObjectMapper objectMapper;
    private final String model;
    private final double temperature;
    private final int maxTokens;
    /** 제공처가 RAW_READ_HOST일 때만 true. 기동 시 한 번 정해진다. */
    private final boolean handles;

    public CloudflareChatStreamer(RestClient.Builder builder,
                                  ObjectMapper objectMapper,
                                  @Value("${rag.chat.base-url}") String baseUrl,
                                  @Value("${rag.chat.api-key}") String apiKey,
                                  @Value("${spring.ai.openai.chat.options.model}") String model,
                                  @Value("${spring.ai.openai.chat.options.temperature:0.2}") double temperature,
                                  @Value("${spring.ai.openai.chat.options.max-tokens:400}") int maxTokens) {
        this.client = builder
                .baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .build();
        this.objectMapper = objectMapper;
        this.model = model;
        this.temperature = temperature;
        this.maxTokens = maxTokens;
        String host = URI.create(baseUrl).getHost();
        this.handles = RAW_READ_HOST.equalsIgnoreCase(host);
        // host를 같이 찍는다. 제공처와 모델이 어긋난 채로 도는 것(예: Cloudflare 토큰으로
        // 다른 제공처를 부르는 것)은 기동 로그에서 바로 보이지 않으면 알아채기 어렵다.
        // 키는 찍지 않는다.
        log.info("답변 제공처: host={}, model={}, maxTokens={}", host, model, maxTokens);
    }

    /**
     * 이 제공처의 스트림을 직접 읽어야 하는지. false면 스트리밍은 Spring AI가 맡는다.
     * 판정 근거와 실측은 클래스 주석에 있다.
     */
    public boolean handles() {
        return handles;
    }

    /**
     * 답변 조각을 생성되는 대로 흘려보낸다.
     *
     * 소켓을 읽는 블로킹 코드라 boundedElastic에서 돌린다. 요청 스레드에서 읽으면
     * 그 스레드가 답변이 끝날 때까지 묶인다.
     */
    public Flux<String> stream(String system, String user) {
        return Flux.<String>create(sink -> read(system, user, sink), FluxSink.OverflowStrategy.BUFFER)
                .subscribeOn(Schedulers.boundedElastic());
    }

    private void read(String system, String user, FluxSink<String> sink) {
        try {
            client.post()
                    .uri("/chat/completions")
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(requestBody(system, user))
                    .exchange((request, response) -> {
                        if (response.getStatusCode().isError()) {
                            throw new IllegalStateException(
                                    "Cloudflare 스트리밍이 " + response.getStatusCode() + "로 거절했습니다");
                        }
                        try (BufferedReader reader = new BufferedReader(
                                new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                // 화면이 닫히면(EventSource close) 더 읽을 이유가 없다.
                                if (sink.isCancelled()) {
                                    break;
                                }
                                String text = textOf(line);
                                if (text != null && !text.isEmpty()) {
                                    sink.next(text);
                                }
                            }
                        }
                        return Boolean.TRUE;
                    });
            sink.complete();
        } catch (Exception e) {
            sink.error(e);
        }
    }

    /**
     * SSE 한 줄에서 답변 조각을 꺼낸다. 해당 줄에 조각이 없으면 null이다.
     *
     * {@code asString()}이 이 클래스의 존재 이유다 — 숫자 노드로 와도 "1"로 읽어 준다.
     */
    private String textOf(String line) {
        if (!line.startsWith("data:")) {
            return null;
        }
        String payload = line.substring("data:".length()).trim();
        if (payload.isEmpty() || DONE.equals(payload)) {
            return null;
        }
        try {
            JsonNode content = objectMapper.readTree(payload)
                    .path("choices").path(0).path("delta").path("content");
            return content.isMissingNode() || content.isNull() ? null : content.asString();
        } catch (Exception e) {
            // 한 줄이 깨졌다고 답변 전체를 버리지 않는다. 남은 조각은 계속 읽는다.
            log.warn("스트리밍 조각을 건너뜁니다: {}", e.toString());
            return null;
        }
    }

    private Map<String, Object> requestBody(String system, String user) {
        return Map.of(
                "model", model,
                "stream", true,
                "temperature", temperature,
                "max_tokens", maxTokens,
                "messages", List.of(
                        Map.of("role", "system", "content", system),
                        Map.of("role", "user", "content", user)));
    }
}
