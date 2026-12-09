package org.openfitnessframework.off.evaluator.fetch;

/**
 * Bytes an evaluation may hold (PROJ-7, AC-39). A fetch takes bytes as they arrive; whoever took
 * them gives them back when they are no longer held. Implementations may block until bytes are free
 * and may throw an unchecked exception when none become free; the fetcher passes that exception on.
 */
public interface Allowance {

  /** No limit: takes and gives nothing. */
  Allowance NONE =
      new Allowance() {
        @Override
        public void take(long bytes) {
          // unlimited
        }

        @Override
        public void give(long bytes) {
          // unlimited
        }
      };

  /**
   * Takes bytes, waiting if needed.
   *
   * @param bytes how many, at least 0
   * @throws InterruptedException if the thread is interrupted while waiting
   */
  void take(long bytes) throws InterruptedException;

  /**
   * Gives bytes back.
   *
   * @param bytes how many, at most what was taken
   */
  void give(long bytes);
}
