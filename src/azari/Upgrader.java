package azari;

import arc.Core;
import mindustry.gen.Building;
import mindustry.graphics.Pal;
import mindustry.type.Category;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.ui.Bar;
import mindustry.world.Block;
import mindustry.world.meta.Stat;

/** Реконструктор Азари: копит ресурсы (и энергию на Т4–Т5), потом она сама в него залетает. */
public class Upgrader extends Block {
    /** Поколение, в которое он улучшает. */
    public final int tier;
    public final ItemStack[] charge;

    public Upgrader(String name, int tier, float power, ItemStack[] build, ItemStack[] charge) {
        super(name);
        this.tier = tier;
        this.charge = charge;
        requirements(Category.units, build);
        size = 3;
        update = true;
        solid = true;
        hasItems = true;
        itemCapacity = 200;
        alwaysUnlocked = true;
        consumeItems(charge);
        if (power > 0f) consumePower(power);
        buildType = UpgraderBuild::new;
    }

    @Override
    public void setStats() {
        super.setStats();
        stats.add(Stat.output, "Azari T" + tier);
    }

    @Override
    public void setBars() {
        super.setBars();
        addBar("azari-charge", (UpgraderBuild b) -> new Bar(() -> Core.bundle.format("azari.charge", tier), () -> Pal.accent, b::filled));
    }

    public class UpgraderBuild extends Building {
        @Override
        public int getMaximumAccepted(Item item) {
            for (ItemStack s : charge) if (s.item == item) return s.amount;
            return 0;
        }

        public float filled() {
            float have = 0f, need = 0f;
            for (ItemStack s : charge) {
                have += Math.min(items.get(s.item), s.amount);
                need += s.amount;
            }
            return have / need;
        }

        public boolean ready() {
            return items.has(charge) && (power == null || !block.hasPower || power.status > 0.9f);
        }

        /** Чего ещё не хватает, словами. */
        public String lacking() {
            StringBuilder out = new StringBuilder();
            for (ItemStack s : charge) {
                int lack = s.amount - items.get(s.item);
                if (lack > 0) out.append(out.length() == 0 ? "" : ", ").append(s.item.localizedName).append(' ').append(lack);
            }
            if (block.hasPower && power != null && power.status <= 0.9f) out.append(out.length() == 0 ? "" : ", ").append(Core.bundle.get("azari.energy"));
            return out.toString();
        }

        public void spend() {
            for (ItemStack s : charge) items.remove(s);
        }
    }
}
