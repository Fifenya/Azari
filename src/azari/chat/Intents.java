package azari.chat;

import java.util.Locale;
import java.util.regex.Pattern;

/** Разбор сообщений игрока по ключевым словам. Не зависит от игры. */
public class Intents {
    public enum Intent {
        teach, follow, free, build, stopBuild, doing, where, see, howAreYou, level, who, thanks, praise, scold, help, bye, greet, unknown
    }

    /** «запомни: вопрос = ответ» */
    private static final Pattern TEACH = Pattern.compile("(?:запомни|remember)\\s*:?\\s*(.+?)\\s*=\\s*(.+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern NAME = Pattern.compile("(?<![\\p{L}])(азари|azari)(?![\\p{L}])");

    public static boolean mentions(String text) {
        return NAME.matcher(text.toLowerCase(Locale.ROOT)).find();
    }

    /** Без имени, знаков препинания и лишних пробелов. */
    public static String normalize(String text) {
        String s = text.toLowerCase(Locale.ROOT).replace('ё', 'е');
        s = NAME.matcher(s).replaceAll(" ");
        return s.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** Вопрос и ответ из команды обучения или null. */
    public static String[] lesson(String text) {
        var m = TEACH.matcher(text);
        if (!m.find()) return null;
        String key = normalize(m.group(1));
        return key.isEmpty() ? null : new String[]{key, m.group(2).trim()};
    }

    public static Intent match(String text) {
        if (lesson(text) != null) return Intent.teach;
        String s = " " + normalize(text) + " ";
        if (has(s, "не ходи за", "свободна", "отдыхай", "гуляй", "отстань", "dont follow", "don t follow", "stop following", "you are free")) return Intent.free;
        if (has(s, "не строй", "хватит строить", "stop building", "don t build", "dont build")) return Intent.stopBuild;
        if (has(s, " построй", " построить можешь", " строй ", "build something", " build a ")) return Intent.build;
        if (has(s, "за мной", "иди сюда", "ко мне", "рядом будь", "follow me", "come here", "come with")) return Intent.follow;
        if (has(s, "что делаешь", "чем занята", "чем занимаешься", "what are you doing", "what you doing")) return Intent.doing;
        if (has(s, " где ты", " ты где", "where are you", "where r u")) return Intent.where;
        if (has(s, "что видишь", "что там", "what do you see", "what s there")) return Intent.see;
        if (has(s, "как дела", "как ты", "как сама", "how are you", "how r u")) return Intent.howAreYou;
        if (has(s, "уровень", "опыт", "навык", " level ", " xp ", "skill")) return Intent.level;
        if (has(s, "кто ты", "ты кто", "who are you")) return Intent.who;
        if (has(s, "спасибо", " спс ", "thank", " thx ")) return Intent.thanks;
        if (has(s, "молодец", "умница", "хорошая работа", "good job", "well done")) return Intent.praise;
        if (has(s, "плохо", "не то", "не надо так", "bad job", "not that", "stop that")) return Intent.scold;
        if (has(s, "помоги", "помощь", "что ты умеешь", " help ", "what can you do")) return Intent.help;
        if (has(s, " пока ", "до встречи", " бай ", " bye ")) return Intent.bye;
        if (has(s, "привет", "здравствуй", " хай ", " ку ", " hi ", " hello ", " hey ")) return Intent.greet;
        return Intent.unknown;
    }

    private static boolean has(String text, String... parts) {
        for (String p : parts) if (text.contains(p)) return true;
        return false;
    }
}
