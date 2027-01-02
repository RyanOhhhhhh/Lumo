package cn.liuguang.nativeapp

import kotlin.math.abs
import kotlin.math.round

// Snap only the cluster query. Canvas and marker positions still use the live camera.
internal fun Frame.markerWindow():Frame {
    val step=96.0/world
    return Frame(round(x/step)*step,round(y/step)*step,zoom)
}

internal class PinIndex(private val pins:List<Pin>) {
    private val horizontal=if(pins.size>=512) pins.indices.sortedBy { pins[it].x } else emptyList()
    private val vertical=if(horizontal.isEmpty()) emptyList() else pins.indices.sortedBy { pins[it].y }

    private fun bound(order:List<Int>,value:Double,upper:Boolean):Int {
        var low=0
        var high=order.size
        while(low<high) {
            val mid=(low+high) ushr 1
            val pin=pins[order[mid]]
            val coord=if(order===horizontal) pin.x else pin.y
            if(coord<value || (upper && coord==value)) low=mid+1 else high=mid
        }
        return low
    }

    fun candidates(frame:Frame,width:Double,height:Double):List<Pin> {
        if(horizontal.isEmpty()) return pins
        val dx=(width/2+50)/frame.world
        val dy=(height/2+50)/frame.world
        val a=bound(horizontal,frame.x-dx,false)
        val b=bound(horizontal,frame.x+dx,true)
        val c=bound(vertical,frame.y-dy,false)
        val d=bound(vertical,frame.y+dy,true)
        // Dense overview: a linear pass is cheaper and retains the original cover order.
        if(minOf(b-a,d-c)>pins.size/3) return pins
        val slice=if(b-a<=d-c) horizontal.subList(a,b) else vertical.subList(c,d)
        return slice.filter { abs(pins[it].x-frame.x)<=dx && abs(pins[it].y-frame.y)<=dy }
            .sorted().map { pins[it] }
    }

    fun clusters(window:Frame,w:Double,h:Double):List<List<Pin>> {
        val width=w+128.0
        val height=h+128.0
        return groups(candidates(window,width,height),window,width,height)
    }
}
