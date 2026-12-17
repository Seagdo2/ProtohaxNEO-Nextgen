package dev.sora.relay.session

import io.netty.channel.ChannelHandler.Sharable
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.MessageToMessageCodec
import io.netty.util.internal.StringUtil
import org.cloudburstmc.netty.channel.raknet.RakReliability
import org.cloudburstmc.netty.channel.raknet.packet.RakMessage
import org.cloudburstmc.protocol.bedrock.netty.BedrockBatchWrapper
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer

/**
 * custom [FrameIdCodec] with reliability support.
 *
 * Cloudburst Protocol 3.0 的流水线里 FrameIdCodec 处理的是
 * RakMessage(inbound) <-> BedrockBatchWrapper(outbound)，而不是裸 ByteBuf。
 * 旧实现仍按 2.x 的 ByteBuf 类型声明 MessageToMessageCodec<Any, ByteBuf>，
 * 3.0 下 outbound 的 BedrockBatchWrapper 不匹配导致所有发往客户端/上游的
 * Bedrock 包都无法编码，本地客户端连上 19132 后一进入登录就失败。
 */
@Sharable
class CustomFrameIdCodec(
    private val frameId: Int = BedrockChannelInitializer.RAKNET_MINECRAFT_ID,
    private val reliability: RakReliability? = null
) : MessageToMessageCodec<RakMessage, BedrockBatchWrapper>() {

    override fun encode(ctx: ChannelHandlerContext, msg: BedrockBatchWrapper, out: MutableList<Any>) {
        val compressed = msg.compressed
            ?: throw IllegalStateException("Bedrock batch was not compressed")
        val buf = ctx.alloc().compositeDirectBuffer(2)
        try {
            buf.addComponent(true, ctx.alloc().ioBuffer(1).writeByte(frameId))
            buf.addComponent(true, compressed.retainedSlice())
            if (reliability == null) {
                out.add(buf.retain())
            } else {
                out.add(RakMessage(buf.retain(), reliability))
            }
        } finally {
            buf.release()
        }
    }

    override fun decode(ctx: ChannelHandlerContext, msg: RakMessage, out: MutableList<Any>) {
        // 与 Cloudburst 3.0 默认 FrameIdCodec 相同的过滤条件
        if (msg.channel() != 0 && msg.reliability() != RakReliability.RELIABLE_ORDERED) {
            return
        }
        val content = msg.content()
        if (!content.isReadable) {
            return
        }
        val id = content.readUnsignedByte().toInt()
        check(id == frameId) { "Invalid frame ID: $id" }
        out.add(
            BedrockBatchWrapper.newInstance(
                content.readRetainedSlice(content.readableBytes()),
                null
            )
        )
    }

    companion object {
        const val NAME = "frame-id-codec-custom"
        val INSTANCE = CustomFrameIdCodec()
    }
}