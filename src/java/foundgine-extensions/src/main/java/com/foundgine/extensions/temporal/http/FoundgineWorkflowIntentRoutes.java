package com.foundgine.extensions.temporal.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.extensions.temporal.hosting.FoundgineWorkflowIntentSubmission;
import com.foundgine.providers.gateway.http.GatewayHttpRoute;
import java.io.IOException;
import java.util.Objects;

/** {@code POST {path}} with {@code { "intent": "...", "businessKey": "...", "payload": { } }}. */
public final class FoundgineWorkflowIntentRoutes {
    private static final ObjectMapper JSON = new ObjectMapper();

    private FoundgineWorkflowIntentRoutes() {}

    public static GatewayHttpRoute map(String path, FoundgineWorkflowIntentSubmission submission) {
        Objects.requireNonNull(submission, "submission");
        return new GatewayHttpRoute("POST", path, true, (req, res) -> {
            int limit = submission.maxPayloadBytes() + FoundgineWorkflowIntentSubmission.MAX_INTENT_BYTES + 4096;
            var bytes = req.body().readNBytes(limit + 1);
            var out = JSON.createObjectNode();
            int status;
            try {
                if (bytes.length > limit) throw new IllegalArgumentException("Payload too large.");
                JsonNode body = JSON.readTree(bytes);
                if (body == null || !body.isObject()) throw new IllegalArgumentException("Request body must be a JSON object.");
                var result = submission.submit(body.path("intent").asText(null), body.path("businessKey").asText(null),
                        body.has("payload") ? body.get("payload").toString() : null);
                status = result.alreadyExisted() ? 200 : 202;
                out.put("workflowId", result.workflowId()).put("alreadyExisted", result.alreadyExisted());
            } catch (IOException invalid) {
                status = 400;
                out.put("error", "Request body must be a JSON object.");
            } catch (IllegalArgumentException refused) {
                status = 400;
                out.put("error", refused.getMessage());
            } catch (SecurityException denied) {
                status = 403;
                out.put("error", denied.getMessage());
            }
            res.status(status);
            res.writeJson(out.toString());
        });
    }
}
