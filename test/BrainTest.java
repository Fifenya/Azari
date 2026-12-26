import azari.ai.Brain;

/** Проверка, что сеть действительно учится: javac + java, без игры. */
public class BrainTest {
    public static void main(String[] args) {
        Brain brain = new Brain(1);
        float[] raid = new float[Brain.INPUTS], calm = new float[Brain.INPUTS];
        raid[4] = 0.8f; raid[5] = 0.9f; // враги и близкая волна
        calm[0] = 0.1f; calm[1] = 0.7f; // мало ресурсов, заводы стоят
        float before = brain.predict(raid)[1];
        for (int i = 0; i < 40; i++) {
            lesson(brain, raid, 1, 0);
            lesson(brain, calm, 0, 1);
        }
        float[] r = brain.predict(raid), c = brain.predict(calm);
        System.out.printf("raid: defense %.2f production %.2f (defense before %.2f)%n", r[1], r[0], before);
        System.out.printf("calm: defense %.2f production %.2f%n", c[1], c[0]);
        if (!(r[1] > 0.8f && r[0] < 0.2f && c[0] > 0.8f && c[1] < 0.2f)) throw new AssertionError("did not learn");
    }

    static void lesson(Brain brain, float[] in, int good, int bad) {
        float[] target = new float[Brain.OUTPUTS], weight = new float[Brain.OUTPUTS];
        target[good] = 1f; weight[good] = 1f; weight[bad] = 1f;
        brain.learn(in, target, weight);
    }
}
