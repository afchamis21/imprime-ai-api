package org.imprime.ai.api.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.model.FileAsset;
import org.imprime.ai.api.model.oci.ObjectStorageKey;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ModelThumbnailService {
    private static final int MAX_THUMBNAIL_BYTES = 2 * 1024 * 1024;
    private static final int MAX_THUMBNAIL_SIDE = 512;

    private final ObjectStorageService objectStorageService;

    public byte[] download(String thumbnailKey) {
        return objectStorageService.downloadBytes(ObjectStorageKey.of(thumbnailKey, FileAsset.AssetType.IMAGE));
    }

    public String upload(FileAsset asset, MultipartFile thumbnail) {
        if (thumbnail == null || thumbnail.isEmpty() || thumbnail.getSize() > MAX_THUMBNAIL_BYTES) {
            return null;
        }

        ObjectStorageKey key = ObjectStorageKey.modelThumbnail(asset);
        boolean uploading = false;
        try (InputStream input = thumbnail.getInputStream();
             MemoryCacheImageInputStream imageInput = new MemoryCacheImageInputStream(input)) {
            ImageReader reader = ImageIO.getImageReadersByFormatName("png").next();
            try {
                reader.setInput(imageInput, true, true);
                if (reader.getWidth(0) > MAX_THUMBNAIL_SIDE || reader.getHeight(0) > MAX_THUMBNAIL_SIDE) {
                    return null;
                }
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                if (!ImageIO.write(reader.read(0), "png", png)) {
                    return null;
                }
                byte[] bytes = png.toByteArray();
                uploading = true;
                objectStorageService.upload(key, new ByteArrayInputStream(bytes), bytes.length, MediaType.IMAGE_PNG_VALUE);
            } finally {
                reader.dispose();
            }

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status != STATUS_COMMITTED) {
                            objectStorageService.deleteAsync(key);
                        }
                    }
                });
            }
            return key.getFullPath();
        } catch (Exception e) {
            if (uploading) {
                objectStorageService.deleteAsync(key);
            }
            log.warn("Could not store model thumbnail for asset [{}]", asset.getGuid(), e);
            return null;
        }
    }
}
