package uk.gov.hmcts.darts.task.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@ConfigurationProperties("darts.automated.task.find-files-from-car")
@Getter
@Setter
@Configuration
public class FindFilesFromCarAutomatedTaskConfig extends AbstractAutomatedTaskConfig {
    private String jobName;
    private String containerName;
    private String storageAccountName;
}
