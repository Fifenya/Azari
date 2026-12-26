import azari.chat.Intents;
import azari.chat.Intents.Intent;

public class IntentsTest {
    public static void main(String[] args) {
        check("Азари, привет!", Intent.greet);
        check("что делаешь?", Intent.doing);
        check("Азари иди за мной", Intent.follow);
        check("не ходи за мной", Intent.free);
        check("ты где?", Intent.where);
        check("как дела", Intent.howAreYou);
        check("молодец", Intent.praise);
        check("запомни: любимый блок = дуо", Intent.teach);
        check("Azari what do you see", Intent.see);
        check("построю тут стену", Intent.unknown);
        check("построй что-нибудь", Intent.build);
        check("не строй", Intent.stopBuild);
        String[] lesson = Intents.lesson("Азари, запомни: Любимый блок? = дуо!");
        if (lesson == null || !lesson[0].equals("любимый блок") || !lesson[1].equals("дуо!")) throw new AssertionError("lesson");
        if (Intents.mentions("лазарит")) throw new AssertionError("name inside a word");
        System.out.println("intents ok");
    }

    static void check(String text, Intent want) {
        Intent got = Intents.match(text);
        if (got != want) throw new AssertionError(text + " -> " + got + ", want " + want);
    }
}
