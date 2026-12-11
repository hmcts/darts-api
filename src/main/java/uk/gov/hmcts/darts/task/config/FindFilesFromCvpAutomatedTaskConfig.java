package uk.gov.hmcts.darts.task.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@ConfigurationProperties("darts.automated.task.find-files-from-cvp")
@Getter
@Setter
@Configuration
public class FindFilesFromCvpAutomatedTaskConfig extends AbstractAutomatedTaskConfig {
    private String jobName;
    private String containerName;
    private String storageAccountName;
}
