package vn.rikkei.helpdesk.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.rikkei.helpdesk.article.Article;

/** Phân tích, kiểm tra và làm sạch JSON đầu ra từ LLM. */
@Component
public class AiOutputParser {

    static final Set<String> VALID_CATEGORIES = Set.of("ACCOUNT", "BILLING", "TECHNICAL", "SHIPPING");
    static final Set<String> VALID_PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "URGENT");
    static final int MAX_ARTICLES = 3;
    static final int MAX_REPLY_DRAFT_LENGTH = 1000;

    private final ObjectMapper objectMapper;

    public AiOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public TriageResponse parseAndSanitize(String rawContent, Map<Long, Article> articlesById, String model) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new AiBadOutputException("AI trả về nội dung rỗng");
        }
        String json = extractFirstJsonObject(rawContent);
        if (json == null) {
            throw new AiBadOutputException("Không tìm thấy JSON hợp lệ trong phản hồi AI");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new AiBadOutputException("JSON từ AI không đúng cú pháp");
        }
        if (root == null || !root.isObject()) {
            throw new AiBadOutputException("Phản hồi AI không phải đối tượng JSON");
        }

        String category = normalizeEnum(root.path("category"), VALID_CATEGORIES);
        String priority = normalizeEnum(root.path("priority"), VALID_PRIORITIES);
        boolean needsReview = (category == null || priority == null);

        List<TriageResponse.SuggestedArticle> articles = sanitizeArticles(root.path("articleIds"), articlesById);
        String replyDraft = sanitizeReplyDraft(root.path("replyDraft"));

        return new TriageResponse(category, priority, articles, replyDraft, needsReview, model);
    }

    private String normalizeEnum(JsonNode node, Set<String> allowed) {
        if (!node.isTextual()) {
            return null;
        }
        String normalized = node.asText().trim().toUpperCase(Locale.ROOT);
        return allowed.contains(normalized) ? normalized : null;
    }

    private List<TriageResponse.SuggestedArticle> sanitizeArticles(JsonNode idsNode, Map<Long, Article> articlesById) {
        List<TriageResponse.SuggestedArticle> result = new ArrayList<>();
        if (!idsNode.isArray()) {
            return result;
        }
        Set<Long> seen = new LinkedHashSet<>();
        for (JsonNode idNode : idsNode) {
            if (!idNode.isIntegralNumber() || !idNode.canConvertToLong()) {
                continue;
            }
            long id = idNode.asLong();
            Article article = articlesById.get(id);
            if (article != null && seen.add(id)) {
                result.add(new TriageResponse.SuggestedArticle(article.getId(), article.getTitle()));
                if (result.size() >= MAX_ARTICLES) {
                    break;
                }
            }
        }
        return result;
    }

    private String sanitizeReplyDraft(JsonNode node) {
        if (!node.isTextual()) {
            return "";
        }
        String trimmed = node.asText().trim();
        if (trimmed.length() > MAX_REPLY_DRAFT_LENGTH) {
            return trimmed.substring(0, MAX_REPLY_DRAFT_LENGTH);
        }
        return trimmed;
    }

    /** Trích xuất đối tượng JSON cân bằng ngoặc đầu tiên (bỏ qua markdown hoặc chữ thừa xung quanh). */
    static String extractFirstJsonObject(String raw) {
        int start = -1;
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;

        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                if (start >= 0) {
                    inString = true;
                }
            } else if (c == '{') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        return raw.substring(start, i + 1);
                    }
                }
            }
        }
        return null;
    }
}
