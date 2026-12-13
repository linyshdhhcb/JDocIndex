module docindex.task.api {
    requires transitive docindex.api;
    requires transitive java.sql;
    exports dev.docindex.task;
    uses dev.docindex.task.TaskProvider;
}
