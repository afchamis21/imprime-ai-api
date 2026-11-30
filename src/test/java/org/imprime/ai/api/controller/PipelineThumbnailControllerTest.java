package org.imprime.ai.api.controller;

import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.order.StartOrderRequest;
import org.imprime.ai.api.http.response.StartOrderResponse;
import org.imprime.ai.api.service.ChatService;
import org.imprime.ai.api.service.OrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PipelineThumbnailControllerTest {

    @AfterEach
    void clearContext() {
        ServiceContext.clear();
    }

    @Test
    void multipartBindsThumbnailToItsOriginalPlateEvenWhenEarlierThumbnailIsMissing() throws Exception {
        OrderService orderService = mock(OrderService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new PipelineController(orderService, mock(ChatService.class))).build();
        var first = new MockMultipartFile("file", "mesa1.stl", "model/stl", new byte[] {1});
        var second = new MockMultipartFile("file", "mesa2.stl", "model/stl", new byte[] {2});
        var thumbnail = new MockMultipartFile("thumbnail-1", "thumbnail.png", "image/png", new byte[] {3});

        when(orderService.start(any(), any(), isNull(), any(), isNull()))
                .thenReturn(new StartOrderResponse("order-guid", null, List.of()));

        mvc.perform(multipart("/order-pipeline/start")
                        .file(first)
                        .file(second)
                        .file(thumbnail)
                        .param("addressGuid", "address-guid")
                        .param("rightsDeclared", "true"))
                .andExpect(status().isOk());

        verify(orderService).start(eq(List.of(first, second)), eq(Arrays.asList(null, thumbnail)), isNull(),
                eq(new StartOrderRequest("address-guid", true, null, null)), isNull());
    }
}
