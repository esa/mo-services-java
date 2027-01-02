/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Generic Transport Framework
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
package esa.mo.mal.impl.transport.body;

import esa.mo.mal.impl.transport.BodyEncoding;
import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALElementsRegistry;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.NotFoundException;
import org.ccsds.moims.mo.mal.OperationField;
import org.ccsds.moims.mo.mal.TypeId;
import org.ccsds.moims.mo.mal.encoding.ElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.encoding.MALEncodingContext;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Element;
import org.ccsds.moims.mo.mal.structures.ElementList;
import org.ccsds.moims.mo.mal.structures.HeterogeneousList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.transport.MALEncodedBody;
import org.ccsds.moims.mo.mal.transport.MALEncodedElement;
import org.ccsds.moims.mo.mal.transport.MALEncodedElementList;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Implementation of the MALMessageBody interface. The class will only decode
 * the body elements when the fields are requested. Until then, the body will
 * remain encoded. This avoid decoding the message body for messages that end up
 * being rejected.
 */
public class LazyMessageBody implements MALMessageBody, java.io.Serializable {

    private static final long serialVersionUID = 222222222222223L;
    /**
     * Factory used to create encoders/decoders.
     */
    protected MALElementStreamFactory encFactory;
    /**
     * Input stream that holds the encoded message body parts.
     */
    protected MALElementInputStream encBodyElements;
    /**
     * True if we have already decoded the body.
     */
    protected boolean decodedBody = false;
    /**
     * The encoding context: the message header, and the operation once known.
     */
    protected final MALEncodingContext ctx;
    /**
     * Number of body parts.
     */
    protected int bodyPartCount;
    /**
     * The decoded body parts.
     */
    protected Object[] messageParts;

    /**
     * Constructor.
     *
     * @param ctx The encoding context to use.
     * @param encFactory The encoder stream factory to use.
     * @param messageParts The message body parts.
     */
    public LazyMessageBody(final MALEncodingContext ctx,
            final MALElementStreamFactory encFactory,
            final Object[] messageParts) {
        this.ctx = ctx;
        this.bodyPartCount = (messageParts != null) ? messageParts.length : 0;
        // Never leave messageParts null while decodedBody is true: an empty body
        // (e.g. a request with no arguments) is passed as null, and the repeated-
        // read guard in decodeMessageBody() would otherwise report it as a failed
        // decode. An empty array encodes as a zero-part body.
        this.messageParts = (messageParts != null) ? messageParts : new Object[0];
        this.encFactory = encFactory;
        decodedBody = true;
    }

    /**
     * Constructor.
     *
     * @param ctx The encoding context to use.
     * @param encFactory The encoder stream factory to use.
     * @param encBodyElements The input stream that holds the encoded body
     * parts.
     */
    public LazyMessageBody(final MALEncodingContext ctx,
            final MALElementStreamFactory encFactory,
            final MALElementInputStream encBodyElements) {
        this.ctx = ctx;
        this.encFactory = encFactory;
        this.encBodyElements = encBodyElements;
    }

    @Override
    public int getElementCount() {
        try {
            decodeMessageBody();
        } catch (MALException ex) {
            // It is in the log already
        }

        return bodyPartCount;
    }

    @Override
    public Object getBodyElement(final int index, final Object element)
            throws IllegalArgumentException, MALException {
        decodeMessageBody();

        if (index >= messageParts.length) {
            throw new IllegalArgumentException("The index is out of bounds!");
        }

        Object bodyPart = messageParts[index];

        // Downcast the List to the provided (specialized) type if
        // it is a Heterogeneous list! Downcasting...
        if (element != null && bodyPart instanceof HeterogeneousList) {
            for (Element entry : (HeterogeneousList) bodyPart) {
                ((HeterogeneousList) element).add(entry);
            }
            return element;
        }

        if (bodyPart instanceof MALEncodedElementList) {
            System.out.println("getBodyElement requesting encoded body list: "
                    + this.decodedBody + " : " + ((MALEncodedElementList) bodyPart).getShortForm());
            bodyPart = decodeEncodedElementListBodyPart(((MALEncodedElementList) bodyPart));
            messageParts[index] = bodyPart;
        }
        if (bodyPart instanceof MALEncodedElement) {
            System.out.println("getBodyElement requesting encoded body: " + this.decodedBody);
        }

        return bodyPart;
    }

    /**
     * Takes the encoded bytes of a received body, to forward it without
     * decoding it. The service of the message does not need to be known then.
     * Afterwards, the encoded body is the only part of this body.
     *
     * @param target The stream factory of the transport that the body will be
     * sent over.
     * @return The encoded body. Null if it must be decoded and encoded again:
     * the target has another encoding, the body is decoded already, or the
     * encoded body depends on the data around it. The latter is the case of
     * the split binary encoding, which collects the Booleans of a whole stream
     * at its start.
     * @throws MALException If the body cannot be read.
     */
    public synchronized MALEncodedBody takeEncodedBody(final MALElementStreamFactory target)
            throws MALException {
        if (decodedBody || !(encBodyElements instanceof ElementInputStream)
                || encFactory.getClass() != target.getClass()
                || BodyEncoding.of(encFactory) == BodyEncoding.SPLIT_BINARY) {
            return null;
        }
        final byte[] encoded = ((ElementInputStream) encBodyElements).takeRemainingEncodedData();
        if (encoded == null) {
            return null;
        }
        final MALEncodedBody body = new MALEncodedBody(new Blob(encoded));
        messageParts = new Object[]{body};
        bodyPartCount = 1;
        decodedBody = true;
        return body;
    }

    /**
     * Encodes the contents of the message body into the provided stream
     *
     * @param streamFactory The stream factory to use for encoder creation.
     * @param enc The output stream to use for encoding.
     * @param outStream Low level output stream to use when have an already
     * encoded body.
     * @param ctx The encoding context.
     * @throws MALException On encoding error.
     */
    public void encodeMessageBody(final MALElementStreamFactory streamFactory,
            final MALElementOutputStream enc,
            final OutputStream outStream,
            final MALEncodingContext ctx) throws MALException {
        // first check to see if we have an already encoded body
        if ((messageParts != null) && (messageParts.length == 1)
                && (messageParts[0] instanceof MALEncodedBody)) {
            enc.flush();

            try {
                outStream.write(((MALEncodedBody) messageParts[0]).getEncodedBody().getValue());
                outStream.flush();
            } catch (IOException ex) {
                throw new MALException("MAL encoded body encoding error", ex);
            }
        } else if (!decodedBody) {
            enc.flush();
        } else {
            final int count = getElementCount();

            MALElementOutputStream benc = enc;
            ByteArrayOutputStream bbaos = null;

            try {
                OperationField[] fields = ctx.getOperationFields();
                for (int i = 0; i < count; i++) {
                    encodeBodyPart(streamFactory, benc, getBodyElement(i, null), fields[i]);
                }
            } catch (NotFoundException ex) {
                Logger.getLogger(LazyMessageBody.class.getName()).log(Level.SEVERE,
                        "The Operation fields could not be found!", ex);
            }
        }

        enc.flush();
        enc.close();
    }

    /**
     * Encodes one part of the body, converting a Java value to its MAL
     * attribute first.
     *
     * @param streamFactory The stream factory.
     * @param enc The output stream.
     * @param obj The part.
     * @param field The operation field of the part.
     * @throws MALException If the part cannot be encoded.
     */
    protected void encodeBodyPart(final MALElementStreamFactory streamFactory,
            final MALElementOutputStream enc, final Object obj, final OperationField field) throws MALException {
        // Attempt to convert if not Element
        Object o = (obj instanceof Element) ? obj : Attribute.javaType2Attribute(obj);

        // if it is already an encoded element then just write it directly
        if (o instanceof MALEncodedElement) {
            enc.writeElement(((MALEncodedElement) o).getEncodedElement(), field);
        } // else if it is a MAL data type object
        else if ((o == null) || (o instanceof Element)) {
            MALElementOutputStream lenc = enc;
            ByteArrayOutputStream lbaos = null;

            // now encode the element
            lenc.writeElement((Element) o, field);
        } else {
            throw new MALException("Unable to encode body object of type: "
                    + o.getClass().getSimpleName());
        }
    }

    /**
     * Decodes the message body. Synchronized because the same body can be
     * decoded from two threads: the thread of a synchronous consumer call
     * unblocked by the interaction handler, and the message dispatcher thread
     * delivering the same message to the interaction listener.
     *
     * @throws MALException if any error detected.
     */
    protected synchronized void decodeMessageBody() throws MALException {
        if (decodedBody) {
            if (messageParts == null) {
                // A previous decode attempt failed; fail loudly instead of
                // letting the callers trip over the null messageParts
                throw new MALException("The Message Body could not be decoded "
                        + "by a previous decoding attempt!");
            }
            return;
        }

        decodedBody = true;

        try {
            OperationField[] fields = ctx.getOperationFields();
            bodyPartCount = fields.length;
            messageParts = new Element[bodyPartCount];

            MALElementInputStream benc = encBodyElements;

            // Iterate through each message part and decode it
            for (int i = 0; i < bodyPartCount; i++) {
                try {
                    messageParts[i] = decodeBodyPart(benc, fields[i], fields[i].getTypeId());
                } catch (MALException ex) {
                    throw unreadable(fields[i], ex);
                } catch (RuntimeException ex) {
                    throw unreadable(fields[i], ex);
                }
            }
        } catch (NotFoundException ex) {
            UnreadableMessageLog.log(ctx.getHeader().getFrom(), "its operation is not known", ex);
            // The operation fields are unknown, so the body structure cannot be
            // recovered. Degrade to an empty body (the historical log-and-continue
            // behavior) instead of leaving messageParts null: otherwise the
            // repeated-read guard above would later report this tolerated path as
            // a SEVERE encoding error.
            if (messageParts == null) {
                bodyPartCount = 0;
                messageParts = new Element[0];
            }
        }
    }

    private UnreadableBodyException unreadable(final OperationField field, final Exception cause) {
        UnreadableMessageLog.log(ctx.getHeader().getFrom(),
                this.getOperationName() + ", field '" + field.getFieldName() + "'", cause);
        return new UnreadableBodyException(cause);
    }

    private String getOperationName() {
        final MALMessageHeader header = ctx.getHeader();
        try {
            return header.getServiceInfo().getName() + "." + header.getMALOperation().getName();
        } catch (NotFoundException ex) { // The fields of an error are always known
            return "area " + header.getServiceArea() + ", service " + header.getService()
                    + ", operation " + header.getOperation();
        }
    }

    /**
     * Decodes a single part of the message body.
     *
     * @param meel The encoded element list.
     * @return The decoded chunk.
     * @throws MALException if any error detected.
     */
    protected Object decodeEncodedElementListBodyPart(MALEncodedElementList meel) throws MALException {
        long sf = (Long) meel.getShortForm();

        // create list of correct type
        long lsf = (-((sf) & 0xFFFFFFL)) & 0xFFFFFFL + (sf & 0xFFFFFFFFFF000000L);
        MALElementsRegistry fr = MALContextFactory.getElementsRegistry();
        final Element created;
        try {
            created = fr.createElement(lsf);
        } catch (Exception ex) {
            throw new MALException("The ElementList could not be created!", ex);
        }
        // The list's element type is known at run time only: each element added
        // is decoded from an element of the list's own short form.
        @SuppressWarnings("unchecked")
        final ElementList<Object> elementList = (ElementList<Object>) created;

        for (MALEncodedElement ele : meel) {
            final ByteArrayInputStream lbais
                    = new ByteArrayInputStream(ele.getEncodedElement().getValue());
            MALElementInputStream lenc = encFactory.createInputStream(lbais);

            try {
                elementList.add(lenc.readElement(fr.createElement(sf), ctx.getOperationFields()[0]));
            } catch (Exception ex) {
                throw new MALException("The Element could not be created!", ex);
            }
        }

        return elementList;
    }

    /**
     * Decodes a single part of the message body.
     *
     * @param decoder The decoder to use.
     * @param field The field information to encode.
     * @param sf The type short form.
     * @return The decoded chunk.
     * @throws MALException if any error detected.
     */
    protected Element decodeBodyPart(final MALElementInputStream decoder,
            OperationField field, Object sf) throws MALException {
        MALElementInputStream lenc = decoder;

        // work out whether it is a MAL element or JAXB element we have received
        if (sf instanceof String) {
            throw new MALException("Marshalling and unmarshalling of "
                    + "JAXB elements is no longer supported!");
        }

        Element element = null;

        // It is not an abstract element:
        if (sf != null) {
            Long absoluteSFP = (Long) sf;
            ChainTransport.LOGGER.log(Level.FINER,
                    "GEN Message decoding body part : Type = {0}", absoluteSFP);

            try {
                element = MALContextFactory.getElementsRegistry().createElement(absoluteSFP);
            } catch (Exception ex) {
                TypeId typeId = new TypeId(absoluteSFP);
                throw new MALException("The Element could not be created: " + typeId.toString(), ex);
            }
        }

        return lenc.readElement(element, field);
    }

    /**
     * Creates the body of a message to send, from its decoded parts.
     *
     * @param header The message header.
     * @param encFactory The stream factory that encodes the body.
     * @param bodyElements The parts of the body.
     * @return The body.
     */
    public static LazyMessageBody createMessageBody(MALMessageHeader header,
            MALElementStreamFactory encFactory, Object[] bodyElements) {
        MALEncodingContext ctx = new MALEncodingContext(header);

        if (bodyElements != null) {
            // Cast to Element if it is a Java native type
            Object[] castedBodyElements = new Object[bodyElements.length];

            for (int i = 0; i < bodyElements.length; i++) {
                castedBodyElements[i] = Attribute.javaType2Attribute(bodyElements[i]);
            }

            bodyElements = castedBodyElements;
        }

        if (header.getIsErrorMessage()) {
            return new ErrorBody(ctx, encFactory, bodyElements);
        }

        if (InteractionType.PUBSUB_VALUE == header.getInteractionType().getValue()) {
            final short stage = header.getInteractionStage().getValue();
            switch (stage) {
                case MALPubSubOperation._REGISTER_STAGE:
                    return new RegisterBody(ctx, encFactory, bodyElements);
                case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
                    return new PublishRegisterBody(ctx, encFactory, bodyElements);
                case MALPubSubOperation._PUBLISH_STAGE:
                    return new PublishBody(ctx, encFactory, bodyElements);
                case MALPubSubOperation._NOTIFY_STAGE:
                    return new NotifyBody(ctx, encFactory, bodyElements);
                case MALPubSubOperation._DEREGISTER_STAGE:
                    return new DeregisterBody(ctx, encFactory, bodyElements);
                default:
                    return new LazyMessageBody(ctx, encFactory, bodyElements);
            }
        }

        return new LazyMessageBody(ctx, encFactory, bodyElements);
    }

    /**
     * Creates the body of a received message, decoded from the stream when
     * first read.
     *
     * @param header The message header.
     * @param encFactory The stream factory that decodes the body.
     * @param encBodyElements The stream positioned at the start of the body.
     * @return The body.
     */
    public static LazyMessageBody createMessageBody(MALMessageHeader header,
            MALElementStreamFactory encFactory, MALElementInputStream encBodyElements) {
        MALEncodingContext ctx = new MALEncodingContext(header);

        if (header.getIsErrorMessage()) {
            return new ErrorBody(ctx, encFactory, encBodyElements);
        }

        if (InteractionType.PUBSUB_VALUE == header.getInteractionType().getValue()) {
            final short stage = header.getInteractionStage().getValue();
            switch (stage) {
                case MALPubSubOperation._REGISTER_STAGE:
                    return new RegisterBody(ctx, encFactory, encBodyElements);
                case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
                    return new PublishRegisterBody(ctx, encFactory, encBodyElements);
                case MALPubSubOperation._PUBLISH_STAGE:
                    return new PublishBody(ctx, encFactory, encBodyElements);
                case MALPubSubOperation._NOTIFY_STAGE:
                    return new NotifyBody(ctx, encFactory, encBodyElements);
                case MALPubSubOperation._DEREGISTER_STAGE:
                    return new DeregisterBody(ctx, encFactory, encBodyElements);
                default:
                    return new LazyMessageBody(ctx, encFactory, encBodyElements);
            }
        }

        return new LazyMessageBody(ctx, encFactory, encBodyElements);
    }
}
