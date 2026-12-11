package uk.gov.hmcts.darts.task.runner.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.darts.audio.service.FindFilesFromCvpOrCarService;
import uk.gov.hmcts.darts.common.repository.AutomatedTaskRepository;
import uk.gov.hmcts.darts.log.api.LogApi;
import uk.gov.hmcts.darts.task.api.AutomatedTaskName;
import uk.gov.hmcts.darts.task.config.FindFilesFromCarAutomatedTaskConfig;
import uk.gov.hmcts.darts.task.runner.AutoloadingManualTask;
import uk.gov.hmcts.darts.task.service.LockService;

@Slf4j
@Component
public class FindFilesFromCarAutomatedTask extends AbstractLockableAutomatedTask<FindFilesFromCarAutomatedTaskConfig>
    implements AutoloadingManualTask {

    private final FindFilesFromCvpOrCarService findFilesFromCarService;

    public FindFilesFromCarAutomatedTask(AutomatedTaskRepository automatedTaskRepository,
                                        FindFilesFromCarAutomatedTaskConfig config,
                                        LogApi logApi, LockService lockService,
                                        FindFilesFromCvpOrCarService findFilesFromCarService) {
        super(automatedTaskRepository, config, logApi, lockService);
        this.findFilesFromCarService = findFilesFromCarService;
    }

    @Override
    public AutomatedTaskName getAutomatedTaskName() {
        return AutomatedTaskName.FIND_FILES_FROM_CAR_TASK_NAME;
    }

    @Override
    protected void runTask() {
        findFilesFromCarService.findFiles(getConfig().getStorageAccountName(), getConfig().getContainerName(),
                                        getConfig().getJobName(), getAutomatedTaskBatchSize());
    }
}
