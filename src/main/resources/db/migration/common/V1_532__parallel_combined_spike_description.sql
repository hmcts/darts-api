UPDATE automated_task
SET task_description = 'DMA-16 Scan the configured CVP and CAR containers in parallel',
    last_modified_ts = CURRENT_TIMESTAMP,
    last_modified_by = 0
WHERE task_name = 'AudioSpikeCombinedFaulty';
