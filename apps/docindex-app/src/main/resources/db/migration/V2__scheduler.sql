-- db-scheduler v16.12.0, postgresql_tables.sql (blob 6ff4d56f60808570f45dc78f1a94b18c35b6b2c7).
-- https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/test/resources/postgresql_tables.sql
-- Licensed under Apache-2.0 (docs/licenses/db-scheduler-Apache-2.0.txt).
-- Adapted here to use the docindex_queue schema.
CREATE SCHEMA docindex_queue;

CREATE TABLE docindex_queue.scheduled_tasks (
    task_name text NOT NULL,
    task_instance text NOT NULL,
    task_data bytea,
    execution_time timestamp with time zone NOT NULL,
    picked boolean NOT NULL,
    picked_by text,
    last_success timestamp with time zone,
    last_failure timestamp with time zone,
    consecutive_failures int,
    last_heartbeat timestamp with time zone,
    version bigint NOT NULL,
    priority smallint,
    PRIMARY KEY (task_name, task_instance)
);

CREATE INDEX execution_time_idx ON docindex_queue.scheduled_tasks (execution_time);
CREATE INDEX last_heartbeat_idx ON docindex_queue.scheduled_tasks (last_heartbeat);
CREATE INDEX priority_execution_time_idx ON docindex_queue.scheduled_tasks (priority DESC, execution_time ASC);
