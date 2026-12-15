package uk.gov.hmcts.darts.audio.service;

@FunctionalInterface
public interface FindFilesFromCvpOrCarService {

    void findFiles(String storageAccountName, String containerName, String jobName, int batchSize);
}
