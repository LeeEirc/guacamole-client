/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.guacamole.tunnel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.apache.guacamole.GuacamoleException;
import org.apache.guacamole.net.DelegatingGuacamoleSocket;
import org.apache.guacamole.net.SimpleGuacamoleTunnel;
import org.apache.guacamole.protocol.GuacamoleInstruction;
import org.apache.guacamole.protocol.GuacamoleStatus;
import org.junit.Assert;
import org.junit.Test;

/**
 * Tests acknowledgment and error handling for HTTP uploads.
 */
public class InputStreamInterceptingFilterTest {

    /**
     * Simulates guacd acknowledging each blob, recording the instructions
     * that would have gone over the tunnel in either direction.
     */
    private static class UploadFilter extends InputStreamInterceptingFilter {

        private final List<String> sent = new ArrayList<>();
        private final List<GuacamoleInstruction> forwarded = new ArrayList<>();
        private GuacamoleStatus status = GuacamoleStatus.SUCCESS;

        UploadFilter(String protocol) {
            super(new SimpleGuacamoleTunnel(new DelegatingGuacamoleSocket(null) {
                @Override
                public String getProtocol() {
                    return protocol;
                }

                @Override
                public boolean isOpen() {
                    return true;
                }
            }));
        }

        @Override
        protected void sendInstruction(GuacamoleInstruction instruction) {
            sent.add(instruction.getOpcode());
            if ("blob".equals(instruction.getOpcode())) {
                try {
                    GuacamoleInstruction ack = filter(new GuacamoleInstruction(
                            "ack", instruction.getArgs().get(0), "Result",
                            Integer.toString(status.getGuacamoleStatusCode())));
                    if (ack != null)
                        forwarded.add(ack);
                }
                catch (GuacamoleException e) {
                    throw new AssertionError(e);
                }
            }
        }

    }

    @Test
    public void testVNCUpload() throws GuacamoleException {
        UploadFilter filter = new UploadFilter("vnc");

        // The opening ACK must still reach the browser.
        GuacamoleInstruction open = new GuacamoleInstruction("ack", "0", "Ready", "0");
        Assert.assertSame(open, filter.filter(open));

        // Each HTTP request consumes the ACKs for its own data.
        filter.interceptStream(0, new ByteArrayInputStream(new byte[8192]));
        Assert.assertEquals(2, filter.sent.size());
        Assert.assertTrue(filter.forwarded.isEmpty());

        // An error on the final blob must fail the POST without implicitly
        // releasing the browser's stream index via a second notification.
        filter.status = GuacamoleStatus.RESOURCE_CONFLICT;
        try {
            filter.interceptStream(0, new ByteArrayInputStream(new byte[1]));
            Assert.fail("Expected the final ACK to fail the upload.");
        }
        catch (GuacamoleStreamException e) {
            Assert.assertEquals(filter.status, e.getStatus());
        }

        Assert.assertTrue(filter.forwarded.isEmpty());
        Assert.assertSame(open, filter.filter(open));
    }

    @Test
    public void testVNCReadFailure() throws GuacamoleException {
        UploadFilter filter = new UploadFilter("vnc");
        try {
            filter.interceptStream(0, new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("Upload interrupted");
                }
            });
            Assert.fail("Expected the HTTP request to fail.");
        }
        catch (GuacamoleStreamException e) {
            Assert.assertEquals(GuacamoleStatus.SERVER_ERROR, e.getStatus());
        }

        // The browser alone sends "end" once the request fails.
        Assert.assertTrue(filter.sent.isEmpty());
    }

    @Test
    public void testOtherProtocols() throws GuacamoleException {
        UploadFilter filter = new UploadFilter("rdp");
        filter.interceptStream(0, new ByteArrayInputStream(new byte[1]));
        Assert.assertEquals(1, filter.forwarded.size());
    }

}
