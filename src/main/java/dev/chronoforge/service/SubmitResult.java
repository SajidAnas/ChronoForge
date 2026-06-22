package dev.chronoforge.service;

import dev.chronoforge.job.Job;

/** Result of a submit: the persisted job and whether it was newly created (vs deduplicated). */
public record SubmitResult(Job job, boolean created) {
}
