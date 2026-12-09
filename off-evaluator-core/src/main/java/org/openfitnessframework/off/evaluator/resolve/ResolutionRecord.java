package org.openfitnessframework.off.evaluator.resolve;

import java.util.List;

/**
 * Where every pinned artifact came from or why none was found. Sources are named, never addressed:
 * the record holds no URL, query string, bytes or token (AC-20).
 *
 * @param entries one per pinned artifact in request order: profile, trust policy, then reports
 * @param unusedFiles the supplied files that resolved nothing, in the order supplied
 */
public record ResolutionRecord(List<RecordEntry> entries, List<UnusedFile> unusedFiles) {
  /** Copies the lists. */
  public ResolutionRecord {
    entries = List.copyOf(entries);
    unusedFiles = List.copyOf(unusedFiles);
  }
}
