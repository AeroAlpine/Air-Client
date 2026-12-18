package pingplus.voicechat.client.gui.air;

/** Exact solution of a critically damped spring. Retargeting keeps velocity continuous. */
public final class Motion {
    private double value, velocity;
    public Motion(double start) { value = start; }
    public float value() { return (float) value; }
    public void snap(double target) { value = target; velocity = 0; }

    public float step(double target, double seconds, double speed) {
        if (seconds >= .5 || (Math.abs(target - value) < .001 && Math.abs(velocity) < .01)) {
            snap(target);
        } else if (seconds > 0) {
            double displacement = value - target;
            double v = velocity + speed * displacement;
            double decay = Math.exp(-speed * seconds);
            value = target + (displacement + v * seconds) * decay;
            velocity = (velocity - speed * v * seconds) * decay;
        }
        return (float) value;
    }

    public static final class Clock {
        private long previous = System.nanoTime();
        public double frame() {
            long now = System.nanoTime();
            double elapsed = (now - previous) * 1e-9;
            previous = now;
            return AirUi.reduced() ? 1 : elapsed*AirStyle.SPEED.factor();
        }
    }
}
