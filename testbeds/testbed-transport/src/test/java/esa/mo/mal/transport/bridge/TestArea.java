/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
 * ----------------------------------------------------------------------------
 * Licensed under the European Space Agency Public License, Version 2.0
 * You may not use this file except in compliance with the License.
 *
 * Except as expressly set forth in this License, the Software is provided to
 * You on an "as is" basis and without warranties of any kind, including without
 * limitation merchantability, fitness for a particular purpose, absence of
 * defects or errors, accuracy or non-infringement of intellectual property rights.
 *
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * ----------------------------------------------------------------------------
 */
package esa.mo.mal.transport.bridge;

import org.ccsds.moims.mo.mal.MALArea;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALInvokeOperation;
import org.ccsds.moims.mo.mal.MALOperation;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.OperationField;
import org.ccsds.moims.mo.mal.ServiceInfo;
import org.ccsds.moims.mo.mal.ServiceKey;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Element;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;

/**
 * A small MAL area for tests, registered as the generated service helpers do:
 * one service with a SEND {@code ping(name)}, a SUBMIT {@code submit(value)},
 * a REQUEST {@code request(name, value) -> reply}, an INVOKE {@code invoke(data)
 * -> ack, response}, a PROGRESS {@code progress(name) -> ack, update, response}
 * and a PUB-SUB {@code monitor -> value}.
 */
final class TestArea {

    static final int AREA = 4250;
    static final int AREA_VERSION = 1;
    static final int SERVICE = 1;
    static final int PING = 1;
    static final int SUBMIT = 2;
    static final int REQUEST = 3;
    static final int INVOKE = 4;
    static final int PROGRESS = 5;
    static final int MONITOR = 6;

    private static boolean registered;

    private TestArea() {
    }

    static synchronized void register() throws MALException {
        if (registered) {
            return;
        }
        final ServiceKey key = new ServiceKey(AREA, AREA_VERSION, new UShort(SERVICE));
        final MALOperation ping = new MALSendOperation(key, new UShort(PING),
                new Identifier("ping"), new UShort(1), new OperationField[]{
                    new OperationField("name", true, Attribute.IDENTIFIER_SHORT_FORM)});
        final MALOperation submit = new MALSubmitOperation(key, new UShort(SUBMIT),
                new Identifier("submit"), new UShort(1), new OperationField[]{
                    new OperationField("value", true, Attribute.UINTEGER_SHORT_FORM)});
        final MALOperation request = new MALRequestOperation(key, new UShort(REQUEST),
                new Identifier("request"), new UShort(1),
                new OperationField[]{
                    new OperationField("name", true, Attribute.IDENTIFIER_SHORT_FORM),
                    new OperationField("value", true, Attribute.UINTEGER_SHORT_FORM)},
                new OperationField[]{
                    new OperationField("reply", true, Attribute.IDENTIFIER_SHORT_FORM)});
        final MALOperation invoke = new MALInvokeOperation(key, new UShort(INVOKE),
                new Identifier("invoke"), new UShort(1), new OperationField[]{
                    new OperationField("data", true, Attribute.BLOB_SHORT_FORM)},
                identifier("ack"), identifier("response"));
        final MALOperation progress = new MALProgressOperation(key, new UShort(PROGRESS),
                new Identifier("progress"), new UShort(1), identifier("name"),
                identifier("ack"), identifier("update"), identifier("response"));
        final MALOperation monitor = new MALPubSubOperation(key, new UShort(MONITOR),
                new Identifier("monitor"), new UShort(1), identifier("value"), null);

        // The service and its area refer to each other; the holder breaks the cycle.
        final MALArea[] area = new MALArea[1];
        final ServiceInfo service = new ServiceInfo(key, new Identifier("TestService"),
                new Element[0], new MALOperation[]{
                    ping, submit, request, invoke, progress, monitor}) {
            @Override
            public MALArea getArea() {
                return area[0];
            }

            @Override
            public MOErrorException generateMOError(final int operationNumber,
                    final int errorNumber, final Object extraInfo) {
                return MALHelper.generateMOError(errorNumber, extraInfo);
            }
        };
        area[0] = new MALArea(new UShort(AREA), new Identifier("TestArea"),
                new UOctet(AREA_VERSION), new Element[0], new ServiceInfo[]{service});
        // As the generated service helpers do: registers the MAL area's element
        // factory (needed to decode attribute body fields) and this area's.
        MALContextFactory.getElementsRegistry().loadFullArea(area[0]);
        try {
            MALContextFactory.registerArea(area[0]);
        } catch (MALException alreadyRegistered) {
            // Already known to the context.
        }
        registered = true;
    }

    /**
     * @param name The name of the field.
     * @return One field that holds an Identifier.
     */
    private static OperationField[] identifier(final String name) {
        return new OperationField[]{
            new OperationField(name, true, Attribute.IDENTIFIER_SHORT_FORM)};
    }

    /**
     * @return The service, once the area is registered.
     */
    static ServiceInfo service() {
        return MALContextFactory.lookupArea(new UShort(AREA), new UOctet(AREA_VERSION))
                .getServiceByNumber(new UShort(SERVICE));
    }
}
