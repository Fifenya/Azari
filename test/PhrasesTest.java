import azari.chat.Phrases;
import java.nio.file.*;
import java.util.*;

public class PhrasesTest {
    public static void main(String[] args) throws Exception {
        Phrases p = new Phrases(Files.readString(Path.of("assets/phrases/ru.txt")));
        int min = 1000, max = 0, total = 0;
        for (String id : p.ids()) {
            int n = p.count(id);
            Set<String> unique = new HashSet<>();
            int bodies = 0;
            int openers = n;
            for (int o = 0; ; o++) {
                try { p.get(id, o, 0); } catch (ArrayIndexOutOfBoundsException e) { openers = o; break; }
            }
            for (int o = 0; o < openers; o++) for (int b = 0; b < n / openers; b++) unique.add(p.get(id, o, b));
            if (n != unique.size() || n < 150 || n > 200) throw new AssertionError(id + " " + n + " unique " + unique.size());
            min = Math.min(min, n); max = Math.max(max, n); total += n;
        }
        System.out.println(p.ids().size() + " situations, " + min + ".." + max + " variants each, total " + total);
    }
}
