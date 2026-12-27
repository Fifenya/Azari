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
        check("Сделай добычу свинца", Intent.mine);
        check("накопай меди", Intent.mine);
        check("поставь буры на титан", Intent.mine);
        check("что такое свинец", Intent.info);
        check("построй турель", Intent.turret);
        check("сделай отчёт", Intent.report);
        check("сделай графит", Intent.make);
        check("нужен кинетический сплав", Intent.make);
        check("сделай добычу свинца", Intent.mine);
        check("проведи электричество", Intent.power);
        check("подведи воду", Intent.liquid);
        check("улучши конвейеры", Intent.belts);
        check("улучшись", Intent.evolve);
        check("какой режим?", Intent.mode);
        check("какой приток ресурсов", Intent.rates);
        check("что с энергией?", Intent.powerState);
        check("нужна энергия", Intent.power);
        check("почини базу", Intent.fix);
        check("принеси патроны", Intent.feed);
        if (!"lead".equals(Intents.ore("Сделай добычу свинца"))) throw new AssertionError("lead");
        if (Intents.yesNo("да, конечно") != 1 || Intents.yesNo("не-а, нет") != -1 || Intents.mood("не очень") != -1 || Intents.mood("норм") != 1) throw new AssertionError("answers");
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
