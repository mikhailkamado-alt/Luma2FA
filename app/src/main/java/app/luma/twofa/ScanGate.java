package app.luma.twofa;

/** One instance per activity. Ignore a stationary label after closing the result.
 *  Cropped misses alone do not prove that the label left the viewfinder. */
final class ScanGate {
    private String previous;
    private int misses;
    private long firstMiss;

    synchronized void restart() {
        misses = 0;
    }

    synchronized boolean candidate(String value, int phase, long now) {
        if (value != null && !value.isEmpty()) {
            misses = 0;
            return !value.equals(previous);
        }
        if (previous != null && phase % 6 == 0) {
            if (misses++ == 0) firstMiss = now;
            if (misses >= 2 && now - firstMiss >= 850) previous = null;
        }
        return false;
    }

    synchronized void delivered(String value) {
        previous = value;
        misses = 0;
    }
}
