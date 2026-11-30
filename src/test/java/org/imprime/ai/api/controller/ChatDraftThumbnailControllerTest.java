package org.imprime.ai.api.controller;

import org.imprime.ai.api.service.ChatRestService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ChatDraftThumbnailControllerTest {
    @Test
    void draftEndpointServesPngByOrderBeforeAChatExists() throws Exception {
        ChatRestService service = mock(ChatRestService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ChatRestController(service)).build();
        byte[] png = {(byte) 0x89, 'P', 'N', 'G'};
        when(service.findDraftModelThumbnail("order-1")).thenReturn(Optional.of(png));

        mvc.perform(get("/chats/draft/model-thumbnail")
                        .param("orderGuid", "order-1")
                        .accept(MediaType.IMAGE_PNG))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(content().bytes(png));
    }
}
