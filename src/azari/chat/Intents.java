package azari.chat;

import java.util.Locale;
import java.util.regex.Pattern;

/** Разбор сообщений игрока по ключевым словам. Не зависит от игры. */
public class Intents {
    public enum Intent {
        teach, mode, rates, powerState, report, belts, power, liquid, make, evolve, mine, turret, fix, feed, info, follow, free, build, stopBuild, doing, where, see, howAreYou, level, who, thanks, praise, scold, help, bye, greet, unknown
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

    private static final String[][] ORES = {
            {"copper", "мед", "copper"}, {"lead", "свин", "lead"}, {"coal", "угол", "угл", "coal"}, {"sand", "песок", "песк", "sand"},
            {"titanium", "титан", "titanium"}, {"thorium", "тори", "thorium"}, {"scrap", "лом", "скрап", "scrap"}};

    /** Какой ресурс просят добывать: внутреннее имя предмета или null. */
    public static String ore(String text) {
        String s = " " + normalize(text) + " ";
        if (s.matches(" (что|зачем|сколько|как|почему|what|why|how) .*")) return null;
        if (!has(s, "добыч", "добуд", "добыва", " бур", "накопа", "копай", "налад", "постав", "сделай", "нужен", "нужна", "нужно", " mine ", "drill", " get ")) return null;
        for (String[] ore : ORES) {
            for (int i = 1; i < ore.length; i++) if (s.contains(" " + ore[i])) return ore[0];
        }
        return null;
    }

    private static final String[][] PRODUCTS = {
            {"graphite", "графит", "graphite"}, {"metaglass", "метастекл", "стекл", "metaglass"}, {"silicon", "кремн", "silicon"},
            {"plastanium", "пластан", "plastanium"}, {"phase-fabric", "фазов", "phase"}, {"surge-alloy", "кинетич", "сплав", "surge"},
            {"pyratite", "пиротит", "пиратит", "pyratite"}, {"blast-compound", "взрывч", "взрывоопасн", "blast"}, {"spore-pod", "спор", "spore"},
            {"azari-azarite", "азарит", "azarite"}};

    private static final String WANT = ".*(сделай|построй|поставь|налад|нужен|нужна|нужно|произв|проведи|подведи|дай |make|build|produce|need).*";

    /** Что просят производить: внутреннее имя предмета или null. */
    public static String product(String text) {
        String s = " " + normalize(text) + " ";
        if (s.matches(" (что|зачем|сколько|как|почему|what|why|how) .*") || !s.matches(WANT + "|.*(производств|завод|линию|production|factory).*")) return null;
        for (String[] p : PRODUCTS) {
            for (int i = 1; i < p.length; i++) if (s.contains(" " + p[i])) return p[0];
        }
        return null;
    }

    /** Ответ «да» (1), «нет» (-1) или ни то ни другое (0). */
    public static int yesNo(String text) {
        String s = " " + normalize(text) + " ";
        if (has(s, " нет ", " неа ", " не ", " no ", " nope ")) return -1;
        return has(s, " да ", " ага ", " угу ", " конечно ", " верно ", " точно ", " yes ", " yep ", " ok ", " ок ") ? 1 : 0;
    }

    /** Настроение ответа на «как дела». */
    public static int mood(String text) {
        String s = " " + normalize(text) + " ";
        if (has(s, "плохо", "не очень", "так себе", "устал", "грустн", "ужас", "хреново", " bad ", "sad", "tired")) return -1;
        return has(s, "хорош", "норм", "отлично", "супер", "класс", "неплохо", " ок ", "good", "fine", "great") ? 1 : 0;
    }

    public static Intent match(String text) {
        if (lesson(text) != null) return Intent.teach;
        String s = " " + normalize(text) + " ";
        if (has(s, "не ходи за", "свободна", "отдыхай", "гуляй", "отстань", "dont follow", "don t follow", "stop following", "you are free")) return Intent.free;
        if (has(s, "какой режим", "что за режим", "game mode", "what mode")) return Intent.mode;
        if (has(s, "приток", "в секунду", "поступает", "сколько ресурс", "per second", "income")) return Intent.rates;
        if (has(s, "что с энерги", "что с электрич", "как энерги", "как там энерги", "как электрич", "power status", "how is power")) return Intent.powerState;
        if (has(s, " отчет", "анализ", " report ")) return Intent.report;
        if (has(s, "улучши конвей", "титановые конвей", "обнови конвей", "upgrade convey", "titanium convey")) return Intent.belts;
        if (has(s, "улучшись", "эволюц", "реконструктор", "evolve", "upgrade yourself", "reconstructor")) return Intent.evolve;
        if (s.matches(WANT) && has(s, " электри", " энерги", " power ", "electricity")) return Intent.power;
        if (s.matches(WANT) && has(s, " вод", " нефт", " water ", " oil ")) return Intent.liquid;
        if (product(text) != null) return Intent.make;
        if (ore(text) != null) return Intent.mine;
        if (has(s, "постав турел", "построй турел", "сделай турел", "нужна турел", "сделай оборон", "build a turret", "build turret")) return Intent.turret;
        if (has(s, "почини", "отремонтируй", " чини ", "repair", " fix ")) return Intent.fix;
        if (has(s, "принеси патрон", "заряди", "дай патрон", "подвези патрон", "load the turret", "bring ammo")) return Intent.feed;
        if (has(s, "что такое", "сколько стоит", "расскажи про", "расскажи о ", "зачем нужен", "зачем нужна", "what is", "how much is", "tell me about")) return Intent.info;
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
