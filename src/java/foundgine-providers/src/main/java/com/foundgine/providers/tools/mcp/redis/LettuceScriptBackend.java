package com.foundgine.providers.tools.mcp.redis;

import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link RedisScriptBackend} over Lettuce. Lettuce is an optional dependency: add {@code io.lettuce:lettuce-core} yourself.
 * Configure a command timeout on the client so a hung server fails the request instead of blocking it.
 *
 * <p>Scripts are invoked by SHA1 ({@code EVALSHA}) so the script text is not re-sent on every call. If the server does
 * not have the script cached (first use, restart, {@code SCRIPT FLUSH}, failover), the call falls back to {@code EVAL},
 * which also caches it.
 */
public final class LettuceScriptBackend implements RedisScriptBackend {
    private static final ConcurrentHashMap<String, String> SCRIPT_HASHES = new ConcurrentHashMap<>();

    private final RedisCommands<String, String> commands;

    public LettuceScriptBackend(RedisCommands<String, String> commands) {
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    @Override
    public List<String> eval(String script, List<String> keys, List<String> args) {
        String[] k = keys.toArray(new String[0]);
        String[] a = args.toArray(new String[0]);
        List<Object> reply;
        try {
            reply = commands.evalsha(sha1(script), ScriptOutputType.MULTI, k, a);
        } catch (RedisCommandExecutionException e) {
            if (!isNoScript(e)) throw e;
            reply = commands.eval(script, ScriptOutputType.MULTI, k, a);
        }
        return toStrings(reply);
    }

    static String sha1(String script) {
        return SCRIPT_HASHES.computeIfAbsent(script, s -> {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        });
    }

    static boolean isNoScript(Throwable e) {
        return e != null && e.getMessage() != null && e.getMessage().regionMatches(true, 0, "NOSCRIPT", 0, 8);
    }

    static List<String> toStrings(List<Object> reply) {
        List<String> out = new ArrayList<>(reply == null ? 0 : reply.size());
        if (reply != null) for (Object o : reply) out.add(String.valueOf(o));
        return out;
    }
}
