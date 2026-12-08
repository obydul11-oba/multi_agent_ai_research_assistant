-- U16: the execution monitor sums spend per execution (Ch.21.2 #10).
CREATE INDEX ix_usage_execution ON llm_usage(execution_id);
