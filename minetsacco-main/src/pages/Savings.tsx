import { useState, useEffect, useCallback } from "react";
import { useAuth } from "@/contexts/AuthContext";
import { nativeFetch } from '@/utils/nativeHttp';
import { formatCurrency } from "@/lib/utils";
import { useRefresh } from "@/contexts/RefreshContext";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Badge } from "@/components/ui/badge";
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogTrigger } from "@/components/ui/dialog";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { useToast } from "@/hooks/use-toast";
import { useTransactionsSubscription } from "@/hooks/useWebSocket";
import { Plus, Search, AlertCircle, ArrowLeftRight } from "lucide-react";
import { Alert, AlertDescription } from "@/components/ui/alert";

import { getApiBaseUrl } from "../config/api";
const API_BASE_URL = getApiBaseUrl();

interface Account {
  id: number;
  member: {
    id: number;
    memberNumber: string;
    firstName: string;
    lastName: string;
    fullName?: string;
  };
  accountType: string;
  balance: number;
  createdAt: string;
}

interface Transaction {
  id: number;
  account: {
    member: {
      memberNumber: string;
      firstName: string;
      lastName: string;
    };
  };
  transactionType: string;
  amount: number;
  description: string;
  transactionDate: string;
}

const SavingsContent = () => {
  const [accounts, setAccounts] = useState<Account[]>([]);
  const [search, setSearch] = useState("");
  const [modalSearch, setModalSearch] = useState("");
  const [loading, setLoading] = useState(true);
  const [depositOpen, setDepositOpen] = useState(false);
  const { toast } = useToast();
  const { session, role } = useAuth();
  const { refreshKey } = useRefresh();

  // Check if user can process transactions
  const canProcessTransactions = role === "ADMIN" || role === "TREASURER" || role === "TELLER";

  // Show message if user doesn't have access

  const fetchActiveMembers = async () => {
    try {
      const response = await nativeFetch(`${API_BASE_URL}/members/status/ACTIVE`, {
        headers: {
          "Authorization": `Bearer ${session?.token}`,
        },
      });
      if (response.ok) {
        const data = await response.json();
        // Members data available if needed for future features
      }
    } catch (error) {
      console.error("Error fetching members:", error);
    }
  };

  const fetchData = async () => {
    setLoading(true);
    try {
      const response = await nativeFetch(`${API_BASE_URL}/accounts`, {
        headers: {
          "Authorization": `Bearer ${session?.token}`,
        },
      });
      
      if (response.ok) {
        const data = await response.json();
        setAccounts(data.data || []);
      } else {
        console.error("Failed to fetch accounts:", response.status);
      }
    } catch (error) {
      console.error("Error fetching accounts:", error);
    }
    setLoading(false);
  };

  useEffect(() => {
    if (session) {
      fetchData();
      fetchActiveMembers();
    }
  }, [session, refreshKey]);

  // Refresh data when dialog opens
  useEffect(() => {
    if (depositOpen && session) {
      fetchData();
    }
  }, [depositOpen]);

  // Handle real-time transaction updates
  const handleTransactionUpdate = useCallback((message: any) => {
    console.log('Real-time transaction update received:', message);
    
    // Show toast notification
    if (message.type === 'TRANSACTION') {
      toast({
        title: "Transaction Processed",
        description: `${message.transactionType}: ${formatCurrency(message.amount)} for account ${message.accountType}`,
      });
    }
    
    // Refresh accounts to show updated balances
    fetchData();
  }, [toast]);

  // Subscribe to WebSocket transaction updates
  useTransactionsSubscription(handleTransactionUpdate);

  const [form, setForm] = useState({
    accountId: "",
    amount: "",
    transactionType: "DEPOSIT" as "DEPOSIT" | "WITHDRAWAL",
    description: "",
    transactionDate: "",
  });

  // ── Transfer Shares state ──────────────────────────────────────────────────
  const [transferOpen, setTransferOpen] = useState(false);
  const [transferModalSearch, setTransferModalSearch] = useState("");
  const [transferToSearch, setTransferToSearch] = useState("");
  const [transferForm, setTransferForm] = useState({
    fromMemberId: "",
    toMemberId: "",
    amount: "",
    description: "",
  });
  const [transferSubmitting, setTransferSubmitting] = useState(false);

  // Unique members for the transfer dropdowns — declared after groupedAccounts below

  const handleTransferShares = async (e: React.FormEvent) => {
    e.preventDefault();

    if (!transferForm.fromMemberId || !transferForm.toMemberId || !transferForm.amount) {
      toast({ title: "Error", description: "Please fill all required fields", variant: "destructive" });
      return;
    }

    if (transferForm.fromMemberId === transferForm.toMemberId) {
      toast({ title: "Error", description: "Source and destination member cannot be the same", variant: "destructive" });
      return;
    }

    const amount = parseFloat(transferForm.amount);
    if (isNaN(amount) || amount <= 0) {
      toast({ title: "Error", description: "Please enter a valid amount greater than zero", variant: "destructive" });
      return;
    }

    // Show the source member's shares balance for a quick sanity check
    const fromMember = accounts.filter(a => a.accountType === "SHARES")
      .find(a => a.member?.id.toString() === transferForm.fromMemberId);
    if (fromMember && amount > fromMember.balance) {
      toast({
        title: "Insufficient Shares",
        description: `Source member only has ${formatCurrency(fromMember.balance)} in shares. Cannot transfer ${formatCurrency(amount)}.`,
        variant: "destructive",
      });
      return;
    }

    setTransferSubmitting(true);
    try {
      const response = await nativeFetch(`${API_BASE_URL}/accounts/transfer-shares`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Authorization": `Bearer ${session?.token}`,
        },
        body: JSON.stringify({
          fromMemberId: parseInt(transferForm.fromMemberId),
          toMemberId: parseInt(transferForm.toMemberId),
          amount,
          description: transferForm.description || "Share transfer",
        }),
      });

      if (response.ok) {
        const fromAcct = accounts.find(a => a.accountType === "SHARES" && a.member?.id.toString() === transferForm.fromMemberId);
        const toAcct   = accounts.find(a => a.accountType === "SHARES" && a.member?.id.toString() === transferForm.toMemberId);
        const fromName = fromAcct ? (fromAcct.member.fullName || `${fromAcct.member.firstName} ${fromAcct.member.lastName}`) : transferForm.fromMemberId;
        const toName   = toAcct   ? (toAcct.member.fullName   || `${toAcct.member.firstName} ${toAcct.member.lastName}`)     : transferForm.toMemberId;

        toast({
          title: "Transfer Successful",
          description: `${formatCurrency(amount)} in shares transferred from ${fromName} to ${toName}. Audit log recorded.`,
        });
        setTransferOpen(false);
        setTransferForm({ fromMemberId: "", toMemberId: "", amount: "", description: "" });
        setTransferModalSearch("");
        setTransferToSearch("");
        fetchData();
      } else {
        const error = await response.json().catch(() => ({ message: "Transfer failed" }));
        toast({ title: "Transfer Failed", description: error.message || "An error occurred", variant: "destructive" });
      }
    } catch {
      toast({ title: "Error", description: "Share transfer failed. Please try again.", variant: "destructive" });
    } finally {
      setTransferSubmitting(false);
    }
  };

  const handleTransaction = async (e: React.FormEvent) => {
    e.preventDefault();
    
    if (!form.accountId || !form.amount) {
      toast({ title: "Error", description: "Please fill all required fields", variant: "destructive" });
      return;
    }

    // Find the selected account to get member ID and account type
    const selectedAccount = accounts.find(a => a.id === parseInt(form.accountId));
    if (!selectedAccount) {
      toast({ title: "Error", description: "Invalid account selected", variant: "destructive" });
      return;
    }

    // Prevent withdrawals from SHARES account
    if (form.transactionType === "WITHDRAWAL" && selectedAccount.accountType === "SHARES") {
      toast({ 
        title: "Not Allowed", 
        description: "Withdrawals from SHARES account are not permitted. Shares can only be refunded when exiting the SACCO.", 
        variant: "destructive" 
      });
      return;
    }

    const endpoint = form.transactionType === "DEPOSIT" 
      ? `${API_BASE_URL}/accounts/deposit`
      : `${API_BASE_URL}/accounts/withdraw`;

    try {
      const response = await nativeFetch(endpoint, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Authorization": `Bearer ${session?.token}`,
        },
        body: JSON.stringify({
          memberId: selectedAccount.member.id,
          accountType: selectedAccount.accountType,
          amount: parseFloat(form.amount),
          description: form.description || `${form.transactionType} transaction`,
          ...(form.transactionDate ? { transactionDate: form.transactionDate } : {}),
        }),
      });

      if (response.ok) {
        toast({ 
          title: "Success", 
          description: `${form.transactionType === "DEPOSIT" ? "Deposit" : "Withdrawal"} processed successfully` 
        });
        setDepositOpen(false);
        setForm({
          accountId: "",
          amount: "",
          transactionType: "DEPOSIT",
          description: "",
          transactionDate: "",
        });
        fetchData();
      } else {
        const error = await response.json();
        toast({ 
          title: "Error", 
          description: error.message || "Transaction failed", 
          variant: "destructive" 
        });
      }
    } catch (error) {
      toast({ title: "Error", description: "Transaction failed", variant: "destructive" });
    }
  };

  // Group accounts by member
  const groupedAccounts = accounts.reduce((acc, account) => {
    // Skip accounts without member data
    if (!account.member || !account.member.id) {
      return acc;
    }
    
    const memberKey = account.member.id;
    if (!acc[memberKey]) {
      acc[memberKey] = {
        member: account.member,
        savingsBalance: 0,
        sharesBalance: 0,
        createdAt: account.createdAt,
        savingsAccountId: null,
        sharesAccountId: null,
      };
    }
    if (account.accountType === "SAVINGS") {
      acc[memberKey].savingsBalance = account.balance;
      acc[memberKey].savingsAccountId = account.id;
    } else if (account.accountType === "SHARES") {
      acc[memberKey].sharesBalance = account.balance;
      acc[memberKey].sharesAccountId = account.id;
    }
    // Use the earliest created date
    if (new Date(account.createdAt) < new Date(acc[memberKey].createdAt)) {
      acc[memberKey].createdAt = account.createdAt;
    }
    return acc;
  }, {} as Record<number, {
    member: Account['member'];
    savingsBalance: number;
    sharesBalance: number;
    createdAt: string;
    savingsAccountId: number | null;
    sharesAccountId: number | null;
  }>);

  const groupedAccountsList = Object.values(groupedAccounts);

  // Alias for the transfer dropdowns
  const memberList = groupedAccountsList;

  const filteredAccounts = groupedAccountsList.filter(a =>
    !search || 
    `${a.member?.fullName || `${a.member?.firstName} ${a.member?.lastName}`} ${a.member?.memberNumber}`.toLowerCase().includes(search.toLowerCase())
  );

  const totalSavings = accounts
    .filter(a => a.accountType === "SAVINGS")
    .reduce((sum, a) => sum + a.balance, 0);

  const totalShares = accounts
    .filter(a => a.accountType === "SHARES")
    .reduce((sum, a) => sum + a.balance, 0);

  return (
    <div>
      <div className="flex items-center justify-between mb-6">
        <div>
          <h1 className="text-3xl font-bold text-foreground">Savings & Deposits</h1>
          <p className="text-muted-foreground">Manage member shares, deposits, and withdrawals</p>
        </div>
        {canProcessTransactions && (
          <div className="flex gap-2">
            {/* ── Transfer Shares Dialog ────────────────────────────────── */}
            <Dialog open={transferOpen} onOpenChange={(open) => {
              setTransferOpen(open);
              if (!open) {
                setTransferModalSearch("");
                setTransferToSearch("");
              }
            }}>
              <DialogTrigger asChild>
                <Button variant="outline">
                  <ArrowLeftRight className="mr-2 h-4 w-4" />
                  Transfer Shares
                </Button>
              </DialogTrigger>
              <DialogContent className="max-w-lg">
                <DialogHeader>
                  <DialogTitle>Transfer Shares Between Members</DialogTitle>
                </DialogHeader>
                <form onSubmit={handleTransferShares} className="space-y-4">
                  {/* From member */}
                  <div className="space-y-2">
                    <Label>From Member (Source) *</Label>
                    <Select
                      value={transferForm.fromMemberId}
                      onValueChange={v => setTransferForm({ ...transferForm, fromMemberId: v })}
                      disabled={loading}
                    >
                      <SelectTrigger>
                        <SelectValue placeholder={loading ? "Loading..." : "Select source member"} />
                      </SelectTrigger>
                      <SelectContent>
                        <div className="px-2 py-1.5 sticky top-0 bg-white z-10">
                          <div className="relative">
                            <Search className="absolute left-2.5 top-2.5 h-4 w-4 text-muted-foreground" />
                            <input
                              className="w-full pl-8 pr-3 py-2 text-sm border rounded-md focus:outline-none focus:ring-2 focus:ring-primary"
                              placeholder="Search by name or member no..."
                              value={transferModalSearch}
                              onChange={e => setTransferModalSearch(e.target.value)}
                              onKeyDown={e => e.stopPropagation()}
                            />
                          </div>
                        </div>
                        {memberList
                          .filter(m => {
                            if (!transferModalSearch) return true;
                            const name = m.member.fullName || `${m.member.firstName} ${m.member.lastName}`;
                            return (
                              name.toLowerCase().includes(transferModalSearch.toLowerCase()) ||
                              (m.member.memberNumber || "").toLowerCase().includes(transferModalSearch.toLowerCase())
                            );
                          })
                          .map(m => {
                            const name = m.member.fullName || `${m.member.firstName} ${m.member.lastName}`;
                            return (
                              <SelectItem
                                key={m.member.id}
                                value={m.member.id.toString()}
                                disabled={m.member.id.toString() === transferForm.toMemberId}
                              >
                                {m.member.memberNumber} — {name}
                                {m.sharesBalance > 0
                                  ? ` (Shares: ${formatCurrency(m.sharesBalance)})`
                                  : " (No shares)"}
                              </SelectItem>
                            );
                          })}
                      </SelectContent>
                    </Select>
                    {transferForm.fromMemberId && (() => {
                      const m = memberList.find(x => x.member.id.toString() === transferForm.fromMemberId);
                      return m ? (
                        <p className="text-xs text-muted-foreground">
                        <span className="font-semibold text-blue-600">{formatCurrency(m.sharesBalance)}</span>
                        </p>
                      ) : null;
                    })()}
                  </div>

                  {/* To member */}
                  <div className="space-y-2">
                    <Label>To Member (Destination) *</Label>
                    <Select
                      value={transferForm.toMemberId}
                      onValueChange={v => setTransferForm({ ...transferForm, toMemberId: v })}
                      disabled={loading}
                    >
                      <SelectTrigger>
                        <SelectValue placeholder={loading ? "Loading..." : "Select destination member"} />
                      </SelectTrigger>
                      <SelectContent>
                        <div className="px-2 py-1.5 sticky top-0 bg-white z-10">
                          <div className="relative">
                            <Search className="absolute left-2.5 top-2.5 h-4 w-4 text-muted-foreground" />
                            <input
                              className="w-full pl-8 pr-3 py-2 text-sm border rounded-md focus:outline-none focus:ring-2 focus:ring-primary"
                              placeholder="Search by name or member no..."
                              value={transferToSearch}
                              onChange={e => setTransferToSearch(e.target.value)}
                              onKeyDown={e => e.stopPropagation()}
                            />
                          </div>
                        </div>
                        {memberList
                          .filter(m => {
                            if (!transferToSearch) return true;
                            const name = m.member.fullName || `${m.member.firstName} ${m.member.lastName}`;
                            return (
                              name.toLowerCase().includes(transferToSearch.toLowerCase()) ||
                              (m.member.memberNumber || "").toLowerCase().includes(transferToSearch.toLowerCase())
                            );
                          })
                          .map(m => {
                            const name = m.member.fullName || `${m.member.firstName} ${m.member.lastName}`;
                            return (
                              <SelectItem
                                key={m.member.id}
                                value={m.member.id.toString()}
                                disabled={m.member.id.toString() === transferForm.fromMemberId}
                              >
                                {m.member.memberNumber} — {name}
                                {` (Shares: ${formatCurrency(m.sharesBalance)})`}
                              </SelectItem>
                            );
                          })}
                      </SelectContent>
                    </Select>
                    {transferForm.toMemberId && (() => {
                      const m = memberList.find(x => x.member.id.toString() === transferForm.toMemberId);
                      return m ? (
                        <p className="text-xs text-muted-foreground">
                          Current shares balance: <span className="font-semibold text-blue-600">{formatCurrency(m.sharesBalance)}</span>
                        </p>
                      ) : null;
                    })()}
                  </div>

                  {/* Amount */}
                  <div className="space-y-2">
                    <Label>Amount (KES) *</Label>
                    <Input
                      type="number"
                      step="0.01"
                      min="0.01"
                      placeholder="0.00"
                      value={transferForm.amount}
                      onChange={e => setTransferForm({ ...transferForm, amount: e.target.value })}
                      required
                    />
                  </div>

                  {/* Description */}
                  <div className="space-y-2">
                    <Label>Reason / Description</Label>
                    <Input
                      placeholder="e.g., Share inheritance transfer"
                      value={transferForm.description}
                      onChange={e => setTransferForm({ ...transferForm, description: e.target.value })}
                    />
                  </div>

                  {/* Summary preview */}
                  {transferForm.fromMemberId && transferForm.toMemberId && transferForm.amount && (
                    <Alert className="bg-amber-50 border-amber-200">
                      <AlertCircle className="h-4 w-4 text-amber-600" />
                      <AlertDescription className="text-xs text-amber-800">
                        This will transfer <strong>{formatCurrency(parseFloat(transferForm.amount || "0"))}</strong> in shares from{" "}
                        <strong>
                          {(() => {
                            const m = memberList.find(x => x.member.id.toString() === transferForm.fromMemberId);
                            return m ? (m.member.fullName || `${m.member.firstName} ${m.member.lastName}`) : "—";
                          })()}
                        </strong>{" "}
                        to{" "}
                        <strong>
                          {(() => {
                            const m = memberList.find(x => x.member.id.toString() === transferForm.toMemberId);
                            return m ? (m.member.fullName || `${m.member.firstName} ${m.member.lastName}`) : "—";
                          })()}
                        </strong>
                        . This action is irreversible and will be recorded in the audit log.
                      </AlertDescription>
                    </Alert>
                  )}

                  <Button type="submit" className="w-full" disabled={transferSubmitting}>
                    {transferSubmitting ? "Processing..." : "Confirm Share Transfer"}
                  </Button>
                </form>
              </DialogContent>
            </Dialog>

            {/* ── New Transaction Dialog ────────────────────────────────── */}
            <Dialog open={depositOpen} onOpenChange={(open) => { setDepositOpen(open); if (!open) setModalSearch(""); }}>
              <DialogTrigger asChild>
                <Button><Plus className="mr-2 h-4 w-4" />New Transaction</Button>
              </DialogTrigger>
            <DialogContent>
              <DialogHeader><DialogTitle>Process Transaction</DialogTitle></DialogHeader>
              <form onSubmit={handleTransaction} className="space-y-4">
                <div className="space-y-2">
                  <Label>Member Account *</Label>
                  <Select
                    value={form.accountId}
                    onValueChange={v => setForm({...form, accountId: v})}
                    disabled={loading || accounts.length === 0}
                  >
                    <SelectTrigger>
                      <SelectValue placeholder={
                        loading ? "Loading accounts..." : 
                        accounts.length === 0 ? "No accounts available" : 
                        "Select member account"
                      } />
                    </SelectTrigger>
                    <SelectContent>
                      <div className="px-2 py-1.5 sticky top-0 bg-white z-10">
                        <div className="relative">
                          <Search className="absolute left-2.5 top-2.5 h-4 w-4 text-muted-foreground" />
                          <input
                            className="w-full pl-8 pr-3 py-2 text-sm border rounded-md focus:outline-none focus:ring-2 focus:ring-primary"
                            placeholder="Search by name or member no..."
                            value={modalSearch}
                            onChange={e => setModalSearch(e.target.value)}
                            onKeyDown={e => e.stopPropagation()}
                          />
                        </div>
                      </div>
                      {accounts.length === 0 ? (
                        <div className="p-2 text-sm text-muted-foreground text-center">
                          No accounts found. Approve members first to create accounts.
                        </div>
                      ) : (
                        accounts
                          .filter(account => form.transactionType === "DEPOSIT" ? account.accountType !== "SHARES" : true)
                          .filter(account => {
                            if (!modalSearch) return true;
                            const fullName = account.member?.fullName || `${account.member?.firstName} ${account.member?.lastName}`;
                            return (
                              fullName.toLowerCase().includes(modalSearch.toLowerCase()) ||
                              (account.member?.memberNumber || "").toLowerCase().includes(modalSearch.toLowerCase())
                            );
                          })
                          .map(account => (
                          <SelectItem key={account.id} value={account.id.toString()}>
                            {account.member?.memberNumber} — {account.member?.fullName || `${account.member?.firstName} ${account.member?.lastName}`} ({account.accountType}) - {formatCurrency(account.balance)}
                          </SelectItem>
                        ))
                      )}
                    </SelectContent>
                  </Select>
                  {accounts.length === 0 && !loading && (
                    <p className="text-xs text-muted-foreground">
                      Accounts are automatically created when members are approved by Treasurer.
                    </p>
                  )}
                </div>
                <div className="space-y-2">
                  <Label>Transaction Type *</Label>
                  <Select value={form.transactionType} onValueChange={v => setForm({...form, transactionType: v as any})}>
                    <SelectTrigger><SelectValue /></SelectTrigger>
                    <SelectContent>
                      <SelectItem value="DEPOSIT">Deposit</SelectItem>
                      <SelectItem value="WITHDRAWAL">Withdrawal</SelectItem>
                    </SelectContent>
                  </Select>
                  {form.transactionType === "DEPOSIT" && (
                    <Alert className="mt-2 bg-blue-50 border-blue-200">
                      <AlertCircle className="h-4 w-4 text-blue-600" />
                      <AlertDescription className="text-xs text-blue-700">
                        This SACCO does not accept share deposits. Only savings and other account types are available.
                      </AlertDescription>
                    </Alert>
                  )}
                  {form.transactionType === "WITHDRAWAL" && form.accountId && 
                   accounts.find(a => a.id === parseInt(form.accountId))?.accountType === "SHARES" && (
                    <Alert variant="destructive" className="mt-2">
                      <AlertCircle className="h-4 w-4" />
                      <AlertDescription className="text-xs">
                        Withdrawals from SHARES accounts are not allowed. Shares represent your ownership in the SACCO and can only be refunded when exiting.
                      </AlertDescription>
                    </Alert>
                  )}
                </div>
                <div className="space-y-2">
                  <Label>Amount (KES) *</Label>
                  <Input 
                    type="number" 
                    step="0.01"
                    value={form.amount} 
                    onChange={e => setForm({...form, amount: e.target.value})} 
                    required 
                    placeholder="0.00"
                  />
                </div>
                <div className="space-y-2">
                  <Label>Description</Label>
                  <Input 
                    value={form.description} 
                    onChange={e => setForm({...form, description: e.target.value})} 
                    placeholder="Optional transaction note"
                  />
                </div>
                <div className="space-y-2">
                  <Label>Date of transaction</Label>
                  <Input
                    type="date"
                    max={new Date().toISOString().slice(0, 10)}
                    value={form.transactionDate}
                    onChange={e => setForm({...form, transactionDate: e.target.value})}
                  />
                  <p className="text-xs text-muted-foreground">Leave blank for today. Choose an earlier date to record it as of the day it really happened.</p>
                </div>
                <Button type="submit" className="w-full">
                  Process {form.transactionType === "DEPOSIT" ? "Deposit" : "Withdrawal"}
                </Button>
              </form>
            </DialogContent>
          </Dialog>
          </div>
        )}
      </div>

      {!canProcessTransactions && (
        <Alert className="mb-6">
          <AlertCircle className="h-4 w-4" />
          <AlertDescription>
            You have view-only access. Contact Teller or Treasurer to process transactions.
          </AlertDescription>
        </Alert>
      )}

      {/* Summary Cards */}
      <div className="grid gap-4 md:grid-cols-3 mb-6">
        <Card className="border-none shadow-sm">
          <CardHeader className="pb-2">
            <CardTitle className="text-sm text-muted-foreground">Total Savings</CardTitle>
          </CardHeader>
          <CardContent>
            <div className="text-2xl font-bold">{formatCurrency(totalSavings)}</div>
          </CardContent>
        </Card>
        <Card className="border-none shadow-sm">
          <CardHeader className="pb-2">
            <CardTitle className="text-sm text-muted-foreground">Total Shares</CardTitle>
          </CardHeader>
          <CardContent>
            <div className="text-2xl font-bold">{formatCurrency(totalShares)}</div>
          </CardContent>
        </Card>
        <Card className="border-none shadow-sm">
          <CardHeader className="pb-2">
            <CardTitle className="text-sm text-muted-foreground">Active Members</CardTitle>
          </CardHeader>
          <CardContent>
            <div className="text-2xl font-bold">{groupedAccountsList.length}</div>
          </CardContent>
        </Card>
      </div>

      {/* Search */}
      <Card className="mb-4 border-none shadow-sm">
        <CardContent className="pt-6">
          <div className="relative">
            <Search className="absolute left-3 top-3 h-4 w-4 text-muted-foreground" />
            <Input 
              placeholder="Search by member name or number..." 
              className="pl-10" 
              value={search} 
              onChange={e => setSearch(e.target.value)} 
            />
          </div>
        </CardContent>
      </Card>

      {/* Accounts Table */}
      <Card className="border-none shadow-sm">
        <CardContent className="p-0">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Member Number</TableHead>
                <TableHead>Member Name</TableHead>
                <TableHead>Savings Balance</TableHead>
                <TableHead>Shares Balance</TableHead>
                <TableHead>Opened</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {loading ? (
                <TableRow>
                  <TableCell colSpan={5} className="text-center py-8 text-muted-foreground">
                    Loading...
                  </TableCell>
                </TableRow>
              ) : filteredAccounts.length === 0 ? (
                <TableRow>
                  <TableCell colSpan={5} className="text-center py-8 text-muted-foreground">
                    No accounts found. Accounts are created automatically when members are approved.
                  </TableCell>
                </TableRow>
              ) : (
                filteredAccounts.map(accountGroup => (
                  <TableRow key={accountGroup.member?.id}>
                    <TableCell className="font-mono text-sm">
                      {accountGroup.member?.memberNumber || "—"}
                    </TableCell>
                    <TableCell className="font-medium">
                      {accountGroup.member?.fullName || `${accountGroup.member?.firstName} ${accountGroup.member?.lastName}`}
                    </TableCell>
                    <TableCell className="font-semibold">
                      {accountGroup.savingsBalance < 0 ? (
                        <span className="text-red-600">{formatCurrency(accountGroup.savingsBalance)}</span>
                      ) : accountGroup.savingsBalance > 0 ? (
                        <span className="text-green-600">{formatCurrency(accountGroup.savingsBalance)}</span>
                      ) : (
                        <span className="text-muted-foreground">—</span>
                      )}
                    </TableCell>
                    <TableCell className="font-semibold">
                      {accountGroup.sharesBalance > 0 ? (
                        <span className="text-blue-600">{formatCurrency(accountGroup.sharesBalance)}</span>
                      ) : (
                        <span className="text-muted-foreground">—</span>
                      )}
                    </TableCell>
                    <TableCell>
                      {new Date(accountGroup.createdAt).toLocaleDateString()}
                    </TableCell>
                  </TableRow>
                ))
              )}
            </TableBody>
          </Table>
        </CardContent>
      </Card>
    </div>
  );
};

const Savings = () => {
  const { role } = useAuth();
  const canProcessTransactions = role === "ADMIN" || role === "TREASURER" || role === "TELLER";
  if (!canProcessTransactions) {
    return (
      <div className="flex items-center justify-center h-96">
        <Card className="w-full max-w-md">
          <CardContent className="pt-6 text-center">
            <AlertCircle className="h-12 w-12 mx-auto mb-4 text-amber-500" />
            <h2 className="text-lg font-semibold mb-2">Access Restricted</h2>
            <p className="text-muted-foreground">Only TREASURER and TELLER can access the Savings module.</p>
          </CardContent>
        </Card>
      </div>
    );
  }
  return <SavingsContent />;
};

export default Savings;
