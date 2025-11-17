package net.tpsdn.mymod;
import net.floodlightcontroller.core.module.IFloodlightService;;
public interface ImymodService extends IFloodlightService{
	void redirectServer(int serverId);
}
