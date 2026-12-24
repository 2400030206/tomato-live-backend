package in.tomato.live;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import in.tomato.live.order.OrderStatus;
import in.tomato.live.support.OrderSupportTools;
import in.tomato.live.support.SupportConfiguration;
import in.tomato.live.support.SupportService;
import in.tomato.live.support.TomatoSupportAgent;
import in.tomato.live.tracking.DelayService;
import in.tomato.live.tracking.TrackingSnapshot;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupportAgentTest {
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    private OrderSupportTools.Context context(boolean paid) {
        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        Instant time = Instant.now();
        var delay = new DelayService.Delay(DelayService.Reason.NO_DELAY, "No threshold crossed", 0L, OrderStatus.PLACED, time);
        var facts = new TrackingSnapshot(id, OrderStatus.PLACED, paid, null, null, null, null, null,
                "PENDING", false, delay, time);
        return new OrderSupportTools.Context(owner, owner, id, facts, List.of(new OrderSupportTools.Step("PLACED", time)));
    }

    private ChatModel model(Function<ChatRequest, AiMessage> respond) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(respond.apply(request)).build();
            }
        };
    }

    private AiMessage call(String name, String args) {
        return AiMessage.from(ToolExecutionRequest.builder().id("call-1").name(name).arguments(args).build());
    }

    @ParameterizedTest
    @ValueSource(strings = {"getOrderStatus", "getPaymentStatus", "getRiderLocation", "getEstimatedDeliveryTime",
            "getDelayReason", "getOrderTimeline", "getDeliveryAssignment"})
    void invokesEveryRealToolAndKeepsPrivateValuesOutOfMessages(String name) {
        var result = new AtomicReference<String>();
        var chat = model(req -> {
            assertThat(req.toolSpecifications()).hasSize(7);
            assertThat(req.messages().toString()).doesNotContain("private@example.org", "SuperSecret", "Gate");
            if (req.messages().getLast() instanceof ToolExecutionResultMessage message) {
                result.set(message.text());
                return AiMessage.from(name);
            }
            return call(name, "{}");
        });
        var agent = new TomatoSupportAgent(chat, metrics, 5, 2);
        try {
            var c = context(true);
            assertThat(agent.choose(c, "Where is my order? private@example.org Gate 2 SuperSecret")).contains(name);
            assertThat(result.get()).isNotBlank().doesNotContain(c.order().toString(), c.owner().toString());
            assertThat(metrics.get("tomato.ai.tools").tag("tool", name).counter().count()).isOne();
        } finally {
            agent.stop();
        }
    }

    @Test
    void openAiAdapterExchangesToolCallsOverHttpUsingALocalProviderStub() throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String response = requests.size() == 1 ? """
                        {"id":"one","model":"gpt-4.1-mini","choices":[{"index":0,"finish_reason":"tool_calls",
                        "message":{"role":"assistant","tool_calls":[{"id":"abc","type":"function",
                        "function":{"name":"getPaymentStatus","arguments":"{}"}}]}}]}
                        """ : """
                        {"id":"two","model":"gpt-4.1-mini","choices":[{"index":0,"finish_reason":"stop",
                        "message":{"role":"assistant","content":"getPaymentStatus"}}]}
                        """;
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        var adapter = OpenAiChatModel.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                .apiKey(UUID.randomUUID().toString()).modelName("gpt-4.1-mini").maxRetries(0).build();
        var agent = new TomatoSupportAgent(adapter, metrics, 8, 2);
        server.start();
        try {
            var facts = context(true);
            var answer = new SupportService(null, null, agent).answer(facts, "Has my payment succeeded?");
            assertThat(answer.responseSource()).isEqualTo("AI_TOOL_CALL");
            assertThat(answer.answer()).contains("verified");
            assertThat(requests).hasSize(2).allSatisfy(body -> assertThat(body)
                    .doesNotContain(facts.owner().toString(), facts.order().toString()));
            var mapper = new ObjectMapper();
            assertThat(mapper.readTree(requests.getFirst()).get("tool_choice").asText()).isEqualTo("required");
            var tool = mapper.readTree(requests.getLast()).at("/messages/3");
            assertThat(tool.get("tool_call_id").asText()).isEqualTo("abc");
            assertThat(mapper.readTree(tool.get("content").asText()).get("verified").asBoolean()).isTrue();
        } finally {
            agent.stop();
            server.stop(0);
        }
    }

    @Test
    void contextsCannotCrossCustomersEvenOnTheSameAgent() throws Exception {
        var chat = model(req -> {
            if (req.messages().getLast() instanceof ToolExecutionResultMessage message) {
                assertThat(message.text()).contains("verified");
                return AiMessage.from("getPaymentStatus");
            }
            return call("getPaymentStatus", "{}");
        });
        var agent = new TomatoSupportAgent(chat, metrics, 5, 2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var service = new SupportService(null, null, agent);
            var first = executor.submit(() -> service.answer(context(true), "Has my payment succeeded?"));
            var second = executor.submit(() -> service.answer(context(false), "Has my payment succeeded?"));
            assertThat(first.get().answer()).contains("has been verified");
            assertThat(second.get().answer()).startsWith("No payment");
            assertThat(first.get().responseSource()).isEqualTo("AI_TOOL_CALL");
            assertThat(second.get().responseSource()).isEqualTo("AI_TOOL_CALL");
            var valid = context(true);
            var invalid = new OrderSupportTools.Context(UUID.randomUUID(), valid.owner(), valid.order(),
                    valid.facts(), valid.timeline());
            assertThatThrownBy(() -> new OrderSupportTools(invalid, metrics).getPaymentStatus())
                    .isInstanceOf(SecurityException.class);
        } finally {
            agent.stop();
        }
    }

    @Test
    void missingKeyQuotaTimeoutUnapprovedArgumentsAndHallucinationsUseRealFallback() {
        assertThat(new SupportConfiguration().supportModel(true, "", "gpt-4.1-mini", 1, 300)).isNull();
        assertFallback(null);
        assertFallback(model(req -> { throw new IllegalStateException("quota exceeded"); }));
        assertFallback(model(req -> {
            try {
                new CountDownLatch(1).await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return AiMessage.from("getOrderStatus");
        }));
        assertFallback(model(req -> AiMessage.from("getOrderStatus")));
        assertFallback(model(req -> call("getOrderStatus", "{\"order_id\":\"different\"}")));
        assertFallback(model(req -> call("cancelOrder", "{}")));
        assertFallback(model(req -> call("getOrderStatus", "{}")));
        for (String fake : List.of("DELIVERED", "eta_minutes=8", "RESTAURANT_DELAY", "paid", "getPaymentStatus")) {
            assertFallback(model(req -> req.messages().size() == 2 ? call("getOrderStatus", "{}") : AiMessage.from(fake)));
        }
    }

    private void assertFallback(ChatModel chat) {
        var agent = new TomatoSupportAgent(chat, metrics, 1, 1);
        try {
            var answer = new SupportService(null, null, agent).answer(context(false), "Where is my order?");
            assertThat(answer.responseSource()).isEqualTo("GROUNDED_FALLBACK");
            assertThat(answer.answer()).contains("payment is pending");
            assertThat(answer.status()).isEqualTo(OrderStatus.PLACED);
            assertThat(answer.etaMinutes()).isNull();
        } finally {
            agent.stop();
        }
    }
}
