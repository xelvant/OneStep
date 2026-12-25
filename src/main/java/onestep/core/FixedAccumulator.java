package onestep.core;

public class FixedAccumulator {
    private double accumulator = 0;
    private final double step;
    private final int maxSteps;
    public FixedAccumulator(double hz, int maxSteps){ this.step=1.0/hz; this.maxSteps=maxSteps; }
    public void add(double dt){ accumulator += dt; if (accumulator > step*maxSteps*2) accumulator = step*maxSteps; }
    public int consume(java.util.function.DoubleConsumer fixed){
        int steps=0;
        while (accumulator >= step && steps < maxSteps){
            fixed.accept(step);
            accumulator -= step;
            steps++;
        }
        if (accumulator > step*maxSteps) accumulator = 0;
        return steps;
    }
    public double alpha(){ return accumulator/step; }
    public void reset(){ accumulator=0; }
}