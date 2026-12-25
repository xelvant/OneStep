package onestep.ai.internal;

/** Array binary heap with lazy decrease-key. Reused by A* and flow-field solvers. */
public final class IntHeap {
    private int[] node = new int[256];
    private float[] priority = new float[256];
    private int size;

    public void clear() { size = 0; }
    public boolean isEmpty() { return size == 0; }
    public int size() { return size; }

    public void push(int n, float p) {
        if (size == node.length) {
            node = java.util.Arrays.copyOf(node, size * 2);
            priority = java.util.Arrays.copyOf(priority, size * 2);
        }
        int i = size++;
        node[i] = n; priority[i] = p;
        while (i > 0) {
            int par = (i - 1) >> 1;
            if (priority[par] <= priority[i]) break;
            swap(par, i); i = par;
        }
    }

    public int pop() {
        int top = node[0];
        size--;
        if (size > 0) {
            node[0] = node[size]; priority[0] = priority[size];
            int i = 0;
            while (true) {
                int l = i * 2 + 1, r = l + 1, best = i;
                if (l < size && priority[l] < priority[best]) best = l;
                if (r < size && priority[r] < priority[best]) best = r;
                if (best == i) break;
                swap(best, i); i = best;
            }
        }
        return top;
    }

    private void swap(int a, int b) {
        int tn = node[a]; node[a] = node[b]; node[b] = tn;
        float tp = priority[a]; priority[a] = priority[b]; priority[b] = tp;
    }
}
