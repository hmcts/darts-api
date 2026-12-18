UPDATE automated_task
SET task_enabled = false,
    task_description = 'Retired DMA-16 task; use AudioSpikeCombined',
    last_modified_ts = CURRENT_TIMESTAMP,
    last_modified_by = 0
WHERE task_name = 'AudioSpikeCombinedFaulty';
