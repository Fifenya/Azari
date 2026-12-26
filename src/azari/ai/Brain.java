package azari.ai;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Random;

/**
 * Маленькая нейросеть: входы -> скрытый слой (tanh) -> выходы (sigmoid).
 * Учится прямо во время игры обратным распространением ошибки.
 * Не зависит от игры, поэтому проверяется отдельно.
 */
public class Brain {
    public static final int INPUTS = 12, HIDDEN = 14, OUTPUTS = 8;
    private static final int MEMORY = 256, REPLAY = 4;
    private static final float RATE = 0.08f;

    private final float[][] w1 = new float[HIDDEN][INPUTS + 1];
    private final float[][] w2 = new float[OUTPUTS][HIDDEN + 1];
    private final Random random;

    // память опыта: без неё сеть быстро забывает редкие ситуации
    private final float[][] memIn = new float[MEMORY][], memTarget = new float[MEMORY][], memWeight = new float[MEMORY][];
    private int memSize, memNext;

    /** Сколько живых примеров сеть уже получила. */
    public int lessons;

    public Brain(long seed) {
        random = new Random(seed);
        reset();
    }

    public void reset() {
        for (float[] row : w1) for (int i = 0; i < row.length; i++) row[i] = (random.nextFloat() - 0.5f) * 0.8f;
        for (float[] row : w2) for (int i = 0; i < row.length; i++) row[i] = (random.nextFloat() - 0.5f) * 0.4f;
        memSize = memNext = lessons = 0;
    }

    public float[] predict(float[] in) {
        return forward(in, new float[HIDDEN]);
    }

    private float[] forward(float[] in, float[] hidden) {
        for (int h = 0; h < HIDDEN; h++) {
            float sum = w1[h][INPUTS];
            for (int i = 0; i < INPUTS; i++) sum += w1[h][i] * in[i];
            hidden[h] = (float) Math.tanh(sum);
        }
        float[] out = new float[OUTPUTS];
        for (int o = 0; o < OUTPUTS; o++) {
            float sum = w2[o][HIDDEN];
            for (int h = 0; h < HIDDEN; h++) sum += w2[o][h] * hidden[h];
            out[o] = (float) (1.0 / (1.0 + Math.exp(-sum)));
        }
        return out;
    }

    /**
     * Урок: target — чего хотелось от выходов, weight — насколько важен каждый (0 — не трогать).
     */
    public void learn(float[] in, float[] target, float[] weight) {
        memIn[memNext] = in.clone();
        memTarget[memNext] = target.clone();
        memWeight[memNext] = weight.clone();
        memNext = (memNext + 1) % MEMORY;
        memSize = Math.min(memSize + 1, MEMORY);
        lessons++;

        step(in, target, weight);
        for (int i = 0; i < REPLAY; i++) {
            int k = random.nextInt(memSize);
            step(memIn[k], memTarget[k], memWeight[k]);
        }
    }

    private void step(float[] in, float[] target, float[] weight) {
        float[] hidden = new float[HIDDEN];
        float[] out = forward(in, hidden);

        // для sigmoid + cross-entropy градиент по сумме равен (out - target)
        float[] dOut = new float[OUTPUTS];
        for (int o = 0; o < OUTPUTS; o++) dOut[o] = (out[o] - target[o]) * weight[o];

        float[] dHidden = new float[HIDDEN];
        for (int h = 0; h < HIDDEN; h++) {
            float sum = 0f;
            for (int o = 0; o < OUTPUTS; o++) sum += dOut[o] * w2[o][h];
            dHidden[h] = sum * (1f - hidden[h] * hidden[h]);
        }

        for (int o = 0; o < OUTPUTS; o++) {
            for (int h = 0; h < HIDDEN; h++) w2[o][h] -= RATE * dOut[o] * hidden[h];
            w2[o][HIDDEN] -= RATE * dOut[o];
        }
        for (int h = 0; h < HIDDEN; h++) {
            for (int i = 0; i < INPUTS; i++) w1[h][i] -= RATE * dHidden[h] * in[i];
            w1[h][INPUTS] -= RATE * dHidden[h];
        }
    }

    public void write(DataOutput out) throws IOException {
        out.writeInt(lessons);
        for (float[] row : w1) for (float v : row) out.writeFloat(v);
        for (float[] row : w2) for (float v : row) out.writeFloat(v);
    }

    public void read(DataInput in) throws IOException {
        lessons = in.readInt();
        for (float[] row : w1) for (int i = 0; i < row.length; i++) row[i] = in.readFloat();
        for (float[] row : w2) for (int i = 0; i < row.length; i++) row[i] = in.readFloat();
    }
}
