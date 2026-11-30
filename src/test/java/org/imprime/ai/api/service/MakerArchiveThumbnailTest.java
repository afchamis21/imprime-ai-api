package org.imprime.ai.api.service;

import org.imprime.ai.api.http.request.maker.CreateArchiveFileRequest;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.FileAsset;
import org.imprime.ai.api.model.MakerArchiveFile;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.MaterialType;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.oci.ObjectStorageKey;
import org.imprime.ai.api.repo.db.MakerArchiveFileRepository;
import org.imprime.ai.api.service.impl.MakerArchiveServiceImpl;
import org.imprime.ai.api.util.JsonCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MakerArchiveThumbnailTest {
    private static final String KEY = "archives/user/model.stl.thumbnail.png";
    private static final String SIGNED_URL = "https://objectstorage.example/p/test";
    private static final MockMultipartFile MODEL =
            new MockMultipartFile("file", "model.stl", "model/stl", new byte[] {1});
    private static final CreateArchiveFileRequest METADATA = new CreateArchiveFileRequest(
            "Suporte VESA", FileFormat3D.STL, MaterialType.PLA, null, null, null,
            BigDecimal.TEN, 25, null, null, null, List.of(), null, null, null
    );

    @Mock private MakerCompanyResolver companyResolver;
    @Mock private MakerArchiveFileRepository archiveRepository;
    @Mock private FileAssetService fileAssetService;
    @Mock private ObjectStorageService storage;
    @Mock private JsonCodec jsonCodec;
    private MakerArchiveServiceImpl service;

    @BeforeEach
    void authenticate() {
        service = new MakerArchiveServiceImpl(companyResolver, archiveRepository, fileAssetService,
                null, null, null, null, null, storage, null, jsonCodec, new ModelThumbnailService(storage));
        Company company = new Company();
        company.setId(10L);
        when(companyResolver.requireActiveMakerCompany()).thenReturn(company);
    }

    @Test
    void uploadsPngAndStoresKeyWhileReturningSignedUrl() throws IOException {
        stubModelUpload();
        when(storage.createPresignedDownloadUrl(any(ObjectStorageKey.class), eq(Duration.ofHours(1))))
                .thenReturn(new ObjectStorageService.PresignedDownloadUrl(SIGNED_URL, Instant.now()));

        assertEquals(SIGNED_URL, service.uploadArchiveFile(MODEL, METADATA, png()).thumbnailUrl());
        ArgumentCaptor<ObjectStorageKey> key = ArgumentCaptor.forClass(ObjectStorageKey.class);
        ArgumentCaptor<InputStream> body = ArgumentCaptor.forClass(InputStream.class);
        verify(storage).upload(key.capture(), body.capture(), anyLong(), eq("image/png"));
        BufferedImage stored = ImageIO.read(body.getValue());
        assertEquals(0xffc5c5cc, stored.getRGB(0, 0));
        assertEquals(0xff8b5cf6, stored.getRGB(15, 15));
        assertEquals(KEY, key.getValue().getFullPath());
        assertEquals(KEY, savedFile().getThumbnailKey());
    }

    @Test
    void invalidPngDoesNotInterruptModelUpload() {
        stubModelUpload();
        MockMultipartFile invalid = new MockMultipartFile("thumbnail", "image.png", "image/png", new byte[] {1});

        assertNull(service.uploadArchiveFile(MODEL, METADATA, invalid).thumbnailUrl());
        assertNull(savedFile().getThumbnailKey());
        verifyNoInteractions(storage);
    }

    @Test
    void ociFailureDoesNotInterruptModelUpload() throws IOException {
        stubModelUpload();
        doThrow(new IllegalStateException("OCI unavailable")).when(storage).upload(any(), any(), anyLong(), any());

        assertNull(service.uploadArchiveFile(MODEL, METADATA, png()).thumbnailUrl());
        assertNull(savedFile().getThumbnailKey());
        verify(storage).deleteAsync(any());
    }

    @Test
    void listingReturnsLegacyUrlAndSignsOnlyItemsOnTheRequestedPage() {
        MakerArchiveFile legacy = new MakerArchiveFile();
        legacy.setId(2L);
        legacy.setThumbnailUrl("https://example.test/legacy.png");
        MakerArchiveFile withThumbnail = new MakerArchiveFile();
        withThumbnail.setId(1L);
        withThumbnail.setThumbnailKey(KEY);
        when(archiveRepository.findAllByCompanyIdAndStatus(10L, StatusCd.ACTIVE))
                .thenReturn(List.of(legacy, withThumbnail));

        var page = service.listFiles(null, null, null, null, true, PageRequest.of(0, 1));

        assertEquals(2, page.totalElements());
        assertEquals(legacy.getThumbnailUrl(), page.content().getFirst().thumbnailUrl());
        verifyNoInteractions(storage);

        when(storage.createPresignedDownloadUrl(any(ObjectStorageKey.class), eq(Duration.ofHours(1))))
                .thenReturn(new ObjectStorageService.PresignedDownloadUrl(SIGNED_URL, Instant.now()));

        var nextPage = service.listFiles(null, null, null, null, true, PageRequest.of(1, 1));

        assertEquals(SIGNED_URL, nextPage.content().getFirst().thumbnailUrl());
        ArgumentCaptor<ObjectStorageKey> key = ArgumentCaptor.forClass(ObjectStorageKey.class);
        verify(storage).createPresignedDownloadUrl(key.capture(), eq(Duration.ofHours(1)));
        assertEquals(KEY, key.getValue().getFullPath());
    }

    private void stubModelUpload() {
        FileAsset asset = new FileAsset();
        asset.setId(5L);
        asset.setName("model.stl");
        asset.setAssetUrl("archives/user/model.stl");
        asset.setAssetType(FileAsset.AssetType.ARCHIVE_3D);
        when(fileAssetService.upload(MODEL, FileAsset.AssetType.ARCHIVE_3D)).thenReturn(asset);
        when(archiveRepository.save(any(MakerArchiveFile.class))).thenAnswer(call -> call.getArgument(0));
    }

    private MakerArchiveFile savedFile() {
        ArgumentCaptor<MakerArchiveFile> file = ArgumentCaptor.forClass(MakerArchiveFile.class);
        verify(archiveRepository).save(file.capture());
        return file.getValue();
    }

    private MockMultipartFile png() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xffc5c5cc);
        image.setRGB(15, 15, 0xff8b5cf6);
        ImageIO.write(image, "png", output);
        return new MockMultipartFile("thumbnail", "image.png", "image/png", output.toByteArray());
    }
}
