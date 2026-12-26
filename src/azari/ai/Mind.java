package azari.ai;

import arc.math.Mathf;

/** Настроение: из него берётся «своя воля». */
public class Mind {
    /** 1 — бодрая, 0 — нужно передохнуть. */
    public float energy = 1f;
    /** Растёт со временем; на 1 хочется побродить / заглянуть к игроку. */
    public float curiosity = Mathf.random(0.6f), social = Mathf.random(0.5f);

    public void update(float seconds, boolean working, boolean resting) {
        energy = Mathf.clamp(energy + seconds * (resting ? 1f / 40f : working ? -1f / 420f : 1f / 600f));
        curiosity = Mathf.clamp(curiosity + seconds / 100f);
        social = Mathf.clamp(social + seconds / 180f);
    }
}
