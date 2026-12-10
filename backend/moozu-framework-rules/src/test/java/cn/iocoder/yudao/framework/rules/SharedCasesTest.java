package cn.iocoder.yudao.framework.rules;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 读取 src/test/resources/rules-poc/cases/cases.json（共享用例唯一权威副本，Go 网关实现 rules-poc/go 读同一份）逐条断言。 */
class SharedCasesTest {

    // USE_LONG_FOR_INTS：否则小整数读成 IntNode，与引擎输出的 LongNode 不相等（Jackson 的坑）
    private static final ObjectMapper MAPPER = tools.jackson.databind.json.JsonMapper.builder()
            .enable(DeserializationFeature.USE_LONG_FOR_INTS).build();

    private static Path root() {
        return Path.of(System.getProperty("rules.poc.root", "src/test/resources/rules-poc")).toAbsolutePath().normalize();
    }

    @TestFactory
    List<DynamicTest> sharedCases() throws IOException {
        Path root = root();
        JsonNode doc = MAPPER.readTree(root.resolve("cases/cases.json").toFile());
        Map<String, PricingEngine> engines = new HashMap<>();
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode c : doc.path("cases")) {
            String id = c.path("id").asText();
            String rulesFile = c.path("rulesFile").asText("rules.json");
            tests.add(DynamicTest.dynamicTest(id + " " + c.path("description").asText(), () -> {
                PricingEngine engine = engines.computeIfAbsent(rulesFile, f -> {
                    try {
                        return new PricingEngine(RuleBook.load(root.resolve("rules").resolve(f)));
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });
                JsonNode actual;
                try {
                    Map<String, Object> out = switch (c.path("kind").asText()) {
                        case "ROOM" -> engine.priceRoom(c.path("input"));
                        case "COMMISSION" -> engine.commission(c.path("input"));
                        default -> throw new IllegalArgumentException("unknown kind");
                    };
                    actual = MAPPER.valueToTree(out);
                } catch (RuleException e) {
                    ObjectNode n = MAPPER.createObjectNode();
                    n.put("error", e.code());
                    actual = n;
                }
                JsonNode got = actual;
                assertEquals(c.path("expected"), got,
                        () -> id + "\n  expected=" + c.path("expected") + "\n  actual  =" + got);
            }));
        }
        assertTrue(tests.size() >= 25, "need >= 25 shared cases");
        return tests;
    }
}
