package uk.gov.hmcts.darts.task.runner.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.darts.audio.service.FindFilesFromCvpOrCarService;
import uk.gov.hmcts.darts.common.repository.AutomatedTaskRepository;
import uk.gov.hmcts.darts.log.api.LogApi;
import uk.gov.hmcts.darts.task.api.AutomatedTaskName;
import uk.gov.hmcts.darts.task.config.FindFilesFromCvpAutomatedTaskConfig;
import uk.gov.hmcts.darts.task.runner.AutoloadingManualTask;
import uk.gov.hmcts.darts.task.service.LockService;

@Slf4j
@Component
public class FindFilesFromCvpAutomatedTask extends AbstractLockableAutomatedTask<FindFilesFromCvpAutomatedTaskConfig>
    implements AutoloadingManualTask {

    private final FindFilesFromCvpOrCarService findFilesFromCvpService;

    public FindFilesFromCvpAutomatedTask(AutomatedTaskRepository automatedTaskRepository,
                                               FindFilesFromCvpAutomatedTaskConfig config,
                                               LogApi logApi, LockService lockService,
                                               FindFilesFromCvpOrCarService findFilesFromCvpService) {
        super(automatedTaskRepository, config, logApi, lockService);
        this.findFilesFromCvpService = findFilesFromCvpService;
    }

    @Override
    public AutomatedTaskName getAutomatedTaskName() {
        return AutomatedTaskName.FIND_FILES_FROM_CVP_TASK_NAME;
    }

    @Override
    protected void runTask() {
        findFilesFromCvpService.findFiles(getConfig().getStorageAccountName(), getConfig().getContainerName(),
                                        getConfig().getJobName(), getAutomatedTaskBatchSize());
    }
}
