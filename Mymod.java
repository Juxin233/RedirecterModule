package net.tpsdn.mymod;

import java.util.*;

import net.floodlightcontroller.core.*;
import net.floodlightcontroller.core.module.*;
import net.floodlightcontroller.packet.*;
import net.floodlightcontroller.staticentry.IStaticEntryPusherService;

import org.projectfloodlight.openflow.protocol.*;
import org.projectfloodlight.openflow.types.*;
import org.projectfloodlight.openflow.protocol.match.*;
import org.projectfloodlight.openflow.protocol.action.*;

public class Mymod implements IFloodlightModule, IOFMessageListener, ImymodService {
	protected IFloodlightProviderService floodlightProvider;
	protected IStaticEntryPusherService flowPusher;
	private Set<String> installedFlows = Collections.synchronizedSet(new HashSet<>());
	final static short Hard_Timeout = 20;
	final static short Idle_Timeout = 5;

	private class Noeud {
		OFPort port;
		MacAddress macAddress;
		IPv4Address ipAddress;
		public Noeud(String ip, String mac, int port) {
			this.port = OFPort.of(port);
			this.macAddress = MacAddress.of(mac);
			this.ipAddress = IPv4Address.of(ip);
		}
	}

	Noeud Host1 = new Noeud("10.0.0.1","00:00:00:00:00:01",1);
	Noeud Server1 = new Noeud("10.0.0.2","00:00:00:00:00:02",2);
	Noeud Server2 = new Noeud("10.0.0.3","00:00:00:00:00:03",3);

	private Timer timer;
	private int currentServer = 1;

	// ========== IOFMessageListener ==========
	@Override
	public String getName() { return Mymod.class.getSimpleName(); }
	
	@Override
	public boolean isCallbackOrderingPrereq(OFType t, String name) { return false; }
	@Override
	public boolean isCallbackOrderingPostreq(OFType t, String name) { return false; }
	
	@Override
	public Command receive(IOFSwitch sw, OFMessage msg, FloodlightContext cntx) {
		if (msg.getType() == OFType.PACKET_IN) {
			Ethernet eth = IFloodlightProviderService.bcStore.get(cntx,
			IFloodlightProviderService.CONTEXT_PI_PAYLOAD);
			if (eth.getEtherType() == EthType.IPv4) {
				IPv4 ipv4 = (IPv4) eth.getPayload();
				IPv4Address srcIp = ipv4.getSourceAddress();
				IPv4Address dstIp = ipv4.getDestinationAddress();
			
				Noeud target = (currentServer == 1) ? Server1 : Server2;
				pushRedirectFlow(sw, srcIp, dstIp, target);
			}
		}
		return Command.CONTINUE;
	}

	// ========== push new flow ==========
	private void pushRedirectFlow(IOFSwitch sw, IPv4Address srcIp, IPv4Address dstIp, Noeud target) {
		OFFactory factory = sw.getOFFactory();

		// build a unique flow name
		String flowName = String.format("redirect-%s-%s", sw.getId().toString(), dstIp.toString());
		String flowNameBack = String.format("redirect-%s-%s", sw.getId().toString(), srcIp.toString());
		
		if (installedFlows.contains(flowName)) {
			System.out.println("Flow already installed: " + flowName);
			return;
		}
		
		if (installedFlows.contains(flowNameBack)) {
			System.out.println("Flow already installed: " + flowNameBack);
			return;
		}
		
		// build go match
		Match.Builder mb = factory.buildMatch()
		.setExact(MatchField.ETH_TYPE, EthType.IPv4);
		mb.setExact(MatchField.IPV4_SRC, srcIp);
		mb.setExact(MatchField.IPV4_DST, dstIp);
		Match match = mb.build();
		
		//build back match
		Match.Builder mbr = factory.buildMatch()
		.setExact(MatchField.ETH_TYPE, EthType.IPv4);
		mbr.setExact(MatchField.IPV4_SRC, dstIp);
		mbr.setExact(MatchField.IPV4_DST, srcIp);
		Match matchr = mbr.build();
		
		// build go actions
		List<OFAction> actions = new ArrayList<>();
		actions.add(factory.actions().buildSetField().setField(factory.oxms().ethDst(target.macAddress)).build());
		actions.add(factory.actions().buildSetField().setField(factory.oxms().ipv4Dst(target.ipAddress)).build());
		actions.add(factory.actions().buildOutput().setPort(target.port).setMaxLen(0xFFFFFFFF).build());
		
		// build back actions
		List<OFAction> actionsr = new ArrayList<>();
		actionsr.add(factory.actions().buildSetField().setField(factory.oxms().ethDst(Host1.macAddress)).build());
		actionsr.add(factory.actions().buildSetField().setField(factory.oxms().ipv4Dst(Host1.ipAddress)).build());
		actionsr.add(factory.actions().buildOutput().setPort(Host1.port).setMaxLen(0xFFFFFFFF).build());

		// build FlowMod
		OFFlowAdd flowAdd = factory.buildFlowAdd()
		.setMatch(match)
		.setPriority(100)
		.setIdleTimeout(Idle_Timeout)
		.setHardTimeout(Hard_Timeout)
		.setBufferId(OFBufferId.NO_BUFFER)
		.setActions(actions)
		.build();

		// build back FlowMod
		OFFlowAdd flowAddr = factory.buildFlowAdd()
		.setMatch(matchr)
		.setPriority(101)
		.setIdleTimeout(Idle_Timeout)
		.setHardTimeout(Hard_Timeout)
		.setBufferId(OFBufferId.NO_BUFFER)
		.setActions(actionsr)
		.build();
		
		// delete old flow
		try {
			flowPusher.deleteEntry(flowName);
			flowPusher.deleteEntry(flowNameBack);
		} catch (Exception e) {
		}

		// push flow 
		flowPusher.addFlow(flowName, flowAdd, sw.getId());
		flowPusher.addFlow(flowNameBack, flowAddr, sw.getId());
		installedFlows.add(flowName);
		installedFlows.add(flowNameBack);
		System.out.println("Pushed redirect flow → " + target.ipAddress.toString() + " (" + flowName + ")");
	}
	
	// ========== IFloodlightModule ==========
	@Override
	public void init(FloodlightModuleContext context) throws FloodlightModuleException {
		floodlightProvider = context.getServiceImpl(IFloodlightProviderService.class);
		flowPusher = context.getServiceImpl(IStaticEntryPusherService.class);
	}
	
	@Override
	public void startUp(FloodlightModuleContext context) {
		floodlightProvider.addOFMessageListener(OFType.PACKET_IN, this);
		System.out.println("Mymod started.");
		startRedirectTimer(10000); 
	}
	
	private void startRedirectTimer(long intervalMs) {
		timer = new Timer();
		timer.scheduleAtFixedRate(new TimerTask() {
			@Override
			public void run() {
				currentServer = (currentServer == 1) ? 2 : 1;
				System.out.println("Timer auto-switch → Server" + currentServer);
		
				// delete all redirect flow
				synchronized (installedFlows) {
					for (String fname : new ArrayList<>(installedFlows)) {
						try {
						flowPusher.deleteEntry(fname);
						installedFlows.remove(fname);
						System.out.println("Deleted flow on switch due to auto-switch: " + fname);
						} catch (Exception e) {
						
						}
					}
				}
			}
		}, 0, intervalMs);
	}
	
	// ========== ImymodService ==========
	@Override
	public void redirectServer(int serverId) {
		currentServer = serverId;
		System.out.println("Manual redirect → Server"+ serverId);
	}
	
	@Override
	public Collection<Class<? extends IFloodlightService>> getModuleServices() {
		return Collections.singletonList(ImymodService.class);
	}
	
	@Override
	public Map<Class<? extends IFloodlightService>, IFloodlightService> getServiceImpls() {
		Map<Class<? extends IFloodlightService>, IFloodlightService> m = new HashMap<>();
		m.put(ImymodService.class, this);
		return m;
	}
	
	@Override
	public Collection<Class<? extends IFloodlightService>> getModuleDependencies() {
		return Arrays.asList(IFloodlightProviderService.class,
		IStaticEntryPusherService.class);
	}
}