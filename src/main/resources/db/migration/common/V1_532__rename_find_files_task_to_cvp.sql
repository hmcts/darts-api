UPDATE automated_task
SET task_name = 'FindFilesFromCVP',
    task_description = 'Find files from the CVP container and record the last successful run time',
    last_modified_ts = CURRENT_TIMESTAMP,
    last_modified_by = 0
WHERE task_name = 'FindFilesFromCVPAndCAR';

UPDATE user_account
SET user_name = 'system_FindFilesFromCVPAutomatedTask',
    user_email_address = 'system_FindFilesFromCVPAutomatedTask@hmcts.net',
    description = 'System user for the CVP find files automated task',
    user_full_name = 'system_FindFilesFromCVPAutomatedTask',
    last_modified_ts = CURRENT_TIMESTAMP,
    last_modified_by = 0
WHERE user_email_address = 'system_FindFilesFromCVPAndCARAutomatedTask@hmcts.net';

UPDATE job_last_successful_run_time
SET job_name = 'find-files-from-cvp'
WHERE job_name = 'find-files-from-cvp-and-car';
