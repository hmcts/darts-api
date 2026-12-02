package uk.gov.hmcts.darts.audio.service;

@FunctionalInterface
public interface FindFilesFromCvpOrCarService {

    void findFilesFromCvp(int batchSize);
}
