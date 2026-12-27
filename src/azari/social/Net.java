package azari.social;

import arc.util.Strings;
import azari.AzariMod;
import mindustry.gen.Call;
import mindustry.gen.Player;

import static mindustry.Vars.*;

/** Обмен между хостом и гостями: отношения и реплика над головой. */
public class Net {
    private static final String BOND = "azari-bond", DELTA = "azari-delta", BUBBLE = "azari-bubble";

    public static void register(AzariMod mod) {
        netServer.addPacketHandler(BOND, (p, data) -> mod.bond.received(p, Strings.parseFloat(data, 0f)));
        if (netClient == null) return;
        netClient.addPacketHandler(DELTA, data -> {
            float d = Strings.parseFloat(data, 0f);
            // чужой сервер не может сильно переписать отношения
            if (!Float.isNaN(d)) mod.bond.addOwn(Math.max(-600f, Math.min(600f, d)));
        });
        netClient.addPacketHandler(BUBBLE, data -> mod.talker.showBubble(data.length() > 450 ? data.substring(0, 450) : data));
    }

    /** Гость сообщает хосту, как его Азари к нему относится. */
    public static void sendBond(float seconds) {
        if (net.client()) Call.serverPacketReliable(BOND, String.valueOf(seconds));
    }

    static void sendDelta(Player p, float seconds) {
        if (net.server() && p.con != null) Call.clientPacketReliable(p.con, DELTA, String.valueOf(seconds));
    }

    public static void sendBubble(String text) {
        if (net.server()) Call.clientPacketReliable(BUBBLE, text);
    }
}
