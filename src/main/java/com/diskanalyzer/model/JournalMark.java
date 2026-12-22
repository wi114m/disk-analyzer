package com.diskanalyzer.model;

/** A position in the NTFS change journal. The id changes when Windows creates the journal anew. */
public record JournalMark(long journalId, long usn) {
}
