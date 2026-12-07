-- V2: task types of an agent version (blueprint Ch.9.3 "taskTypes ... are catalog metadata read by Java";
-- used by the recommendation score term T, Ch.10.3). Appendix B has no column for them. PROGRESS.md D11.
ALTER TABLE agent_versions ADD COLUMN task_types text[] NOT NULL DEFAULT '{}';
