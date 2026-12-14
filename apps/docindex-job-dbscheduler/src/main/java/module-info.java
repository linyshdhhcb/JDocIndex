module docindex.job.dbscheduler {
    requires transitive docindex.store.postgres;
    requires com.github.kagkarlsson.scheduler;
    exports dev.docindex.job.dbscheduler;
}
