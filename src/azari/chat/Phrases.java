package azari.chat;

import java.util.*;

/**
 * Фразы составляются из зачина и основы: «зачины × основы» вариантов на ситуацию.
 * Формат файла: «=имя|зачин|зачин», затем «#ситуация имя» и по основе на строку.
 */
public class Phrases {
    private final Map<String, String[]> openers = new HashMap<>(), bodies = new HashMap<>();
    private final ArrayDeque<String> recent = new ArrayDeque<>();
    private final Random random = new Random();

    public Phrases(String source) {
        Map<String, String[]> groups = new HashMap<>();
        String id = null;
        List<String> list = new ArrayList<>();
        for (String line : (source + "\n#end end").split("\r?\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("=")) {
                String[] parts = line.substring(1).split("\\|");
                groups.put(parts[0], Arrays.copyOfRange(parts, 1, parts.length));
            } else if (line.startsWith("#")) {
                if (id != null) bodies.put(id, list.toArray(new String[0]));
                list = new ArrayList<>();
                String[] head = line.substring(1).split(" ");
                id = head[0].equals("end") ? null : head[0];
                if (id != null) openers.put(id, Objects.requireNonNull(groups.get(head[1]), head[1]));
            } else {
                list.add(line);
            }
        }
    }

    public Set<String> ids() {
        return bodies.keySet();
    }

    public int count(String id) {
        return bodies.containsKey(id) ? openers.get(id).length * bodies.get(id).length : 0;
    }

    public String get(String id, int opener, int body) {
        return openers.get(id)[opener] + " " + bodies.get(id)[body];
    }

    /** Случайная фраза, не из недавних. Null, если такой ситуации нет. */
    public String random(String id) {
        if (count(id) == 0) return null;
        String text = null;
        for (int i = 0; i < 8; i++) {
            text = get(id, random.nextInt(openers.get(id).length), random.nextInt(bodies.get(id).length));
            if (!recent.contains(text)) break;
        }
        recent.add(text);
        if (recent.size() > 60) recent.poll();
        return text;
    }
}
