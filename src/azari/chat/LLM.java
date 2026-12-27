package azari.chat;

import arc.Core;
import arc.func.Cons;
import arc.struct.Seq;
import arc.util.Http;
import arc.util.Log;
import arc.util.serialization.Jval;

/**
 * Разговорный ИИ: любой сервис с OpenAI-совместимым API (Ollama, LM Studio, OpenRouter, Groq...).
 * Адрес, модель и ключ задаёт игрок; они лежат только в настройках игры.
 * Модель умеет лишь говорить: команды в игре выполняет код мода.
 */
public class LLM {
    private static final int HISTORY = 12, MAX_REPLY = 400;
    private final Seq<String[]> history = new Seq<>();
    public boolean busy;

    public static String url() {
        return Core.settings.getString("azari-ai-url", "").trim().replaceAll("/+$", "");
    }

    public static String model() {
        return Core.settings.getString("azari-ai-model", "").trim();
    }

    public static String key() {
        return Core.settings.getString("azari-ai-key", "").trim();
    }

    public boolean ready() {
        return Core.settings.getBool("azari-ai-on", false) && !url().isEmpty() && !model().isEmpty();
    }

    /** Без шифрования ключ и переписку можно слать только в свою локальную сеть. */
    public static boolean safe(String url) {
        return url.startsWith("https://")
                || url.matches("http://(localhost|127\\.\\d+\\.\\d+\\.\\d+|10\\.\\d+\\.\\d+\\.\\d+|192\\.168\\.\\d+\\.\\d+|172\\.(1[6-9]|2\\d|3[01])\\.\\d+\\.\\d+)([:/].*)?");
    }

    /** Её собственный вопрос, чтобы модель понимала ответ на него. */
    public void remember(String said) {
        if (!history.isEmpty() && history.peek()[1].equals(said)) return;
        history.add(new String[]{"assistant", said});
        while (history.size > HISTORY) history.remove(0);
    }

    public void forget() {
        history.clear();
    }

    public void ask(String system, String message, Cons<String> done, Cons<String> failed) {
        if (!safe(url())) {
            failed.get("http:// — только для локального адреса");
            return;
        }
        busy = true;
        Jval messages = Jval.newArray();
        messages.add(msg("system", system));
        for (String[] h : history) messages.add(msg(h[0], h[1]));
        messages.add(msg("user", message));
        Jval body = Jval.newObject().put("model", model()).put("messages", messages).put("max_tokens", 600);

        auth(Http.post(url() + "/chat/completions", body.toString(Jval.Jformat.plain)).header("Content-Type", "application/json"))
                .timeout(60000)
                .error(e -> fail(e, failed))
                .submit(res -> {
                    try {
                        String text = clean(Jval.read(res.getResultAsString()).get("choices").asArray().first().get("message").getString("content", ""));
                        if (text.isEmpty()) throw new Exception("empty answer");
                        Core.app.post(() -> {
                            busy = false;
                            history.add(new String[]{"user", message});
                            history.add(new String[]{"assistant", text});
                            while (history.size > HISTORY) history.remove(0);
                            done.get(text);
                        });
                    } catch (Exception e) {
                        fail(e, failed);
                    }
                });
    }

    /** Список моделей сервиса, чтобы не вводить название по памяти. */
    public void models(Cons<Seq<String>> done, Cons<String> failed) {
        if (!safe(url())) {
            failed.get("http:// — только для локального адреса");
            return;
        }
        auth(Http.get(url() + "/models")).timeout(15000)
                .error(e -> Core.app.post(() -> failed.get(String.valueOf(e.getMessage()))))
                .submit(res -> {
                    try {
                        Seq<String> ids = new Seq<>();
                        for (Jval m : Jval.read(res.getResultAsString()).get("data").asArray()) ids.add(m.getString("id"));
                        Core.app.post(() -> done.get(ids));
                    } catch (Exception e) {
                        Core.app.post(() -> failed.get(String.valueOf(e.getMessage())));
                    }
                });
    }

    private static Http.HttpRequest auth(Http.HttpRequest request) {
        return key().isEmpty() ? request : request.header("Authorization", "Bearer " + key());
    }

    private static Jval msg(String role, String content) {
        return Jval.newObject().put("role", role).put("content", content);
    }

    /** Одна короткая строка без разметки игры и без «размышлений» модели. */
    public static String clean(String text) {
        String s = text.replaceAll("(?s)<think>.*?(</think>|$)", "").replaceAll("\\[#?[A-Za-z0-9]*\\]", "").replaceAll("[\\[\\]]", "").replaceAll("\\s+", " ").trim();
        return s.length() > MAX_REPLY ? s.substring(0, MAX_REPLY - 1) + "…" : s;
    }

    private void fail(Throwable e, Cons<String> failed) {
        // ключ в журнал не пишем
        Log.warn("[Azari] AI request failed: @", e.getMessage());
        Core.app.post(() -> {
            busy = false;
            failed.get(String.valueOf(e.getMessage()));
        });
    }
}
