import { useState, useEffect } from "react";
import { useAuth } from "@/contexts/AuthContext";
import { nativeFetch } from '@/utils/nativeHttp';
import { formatCurrency } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Badge } from "@/components/ui/badge";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { useToast } from "@/hooks/use-toast";
import { Search, Plus, AlertCircle } from "lucide-react";
import { Alert, AlertDescription } from "@/components/ui/alert";

import { getApiBaseUrl } from "../config/api";
const API_BASE_URL = getApiBaseUrl();

interface Loan {
  id: number;
  loanNumber: string;
  member: {
    id: number;
    memberNumber: string;
    firstName: string;
    lastName: string;
    employeeId: string;
    bankName: string;
    bankAccountNumber: string;
    bankBranch: string;
  };
  amount: number;
  outstandingBalance: number;
  monthlyRepayment: number;
  status: string;
}

interface LoanRepayment {
  id: number;
  amount: number;
  principalAmount?: number;
  interestAmount?: number;
  paymentMethod: string;
  referenceNumber: string;
  paymentDate: string;
  recordedBy: {
    username: string;
  };
}

interface AmortizationSchedule {
  loanId: number;
  principal: number;
  totalRepayable: number;
  totalRepaid: number;
  outstandingBalance: number;
  monthlyPayment: number;
  remainingMonths: number;
  totalMonths: number;
}

const LoanRepaymentRecording = () => {
  const [loans, setLoans] = useState<Loan[]>([]);
  const [selectedLoan, setSelectedLoan] = useState<Loan | null>(null);
  const [repayments, setRepayments] = useState<LoanRepayment[]>([]);
  const [schedule, setSchedule] = useState<AmortizationSchedule | null>(null);
  const [totalInterestCollected, setTotalInterestCollected] = useState<number>(0);
  const [loading, setLoading] = useState(false);
  const [searchInput, setSearchInput] = useState("");
  const [repaymentDialogOpen, setRepaymentDialogOpen] = useState(false);
  const [repaymentForm, setRepaymentForm] = useState({
    amount: "",
    principalAmount: "",
    interestAmount: "",
    paymentMethod: "CASH",
    referenceNumber: "",
    paymentDate: new Date().toISOString().split("T")[0],
  });
  const [validationError, setValidationError] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const { toast } = useToast();
  const { session, role } = useAuth();

  const canRecordRepayments = ["TELLER", "TREASURER"].includes(role || "");

  useEffect(() => {
    if (!canRecordRepayments) return;
    fetchActiveLoans();
  }, [session]);

  const fetchActiveLoans = async () => {
    try {
      const response = await nativeFetch(`${API_BASE_URL}/loans`, {
        headers: { "Authorization": `Bearer ${session?.token}` },
      });
      if (response.ok) {
        const data = await response.json();
        // Filter to only DISBURSED and ACTIVE loans
        const activeLoans = (data.data || []).filter((l: Loan) => 
          ["DISBURSED", "ACTIVE"].includes(l.status)
        );
        setLoans(activeLoans);
      }
    } catch (error) {
      console.error("Error fetching loans:", error);
    }
  };

  const fetchLoanDetails = async (loanId: number) => {
    setLoading(true);
    try {
      const [repaymentRes, scheduleRes] = await Promise.all([
        nativeFetch(`${API_BASE_URL}/loans/${loanId}/repayments`, {
          headers: { "Authorization": `Bearer ${session?.token}` },
        }),
        nativeFetch(`${API_BASE_URL}/loans/${loanId}/schedule`, {
          headers: { "Authorization": `Bearer ${session?.token}` },
        }),
      ]);

      if (repaymentRes.ok) {
        const data = await repaymentRes.json();
        setRepayments(data.data || []);
        // Calculate total interest collected from all repayments
        const totalInterest = (data.data || []).reduce((sum: number, repayment: LoanRepayment) => {
          return sum + (repayment.interestAmount || 0);
        }, 0);
        setTotalInterestCollected(totalInterest);
      }

      if (scheduleRes.ok) {
        const data = await scheduleRes.json();
        setSchedule(data.data);
      }
    } catch (error) {
      console.error("Error fetching loan details:", error);
    } finally {
      setLoading(false);
    }
  };

  const handleSelectLoan = (loan: Loan) => {
    setSelectedLoan(loan);
    fetchLoanDetails(loan.id);
  };

  const handleRecordRepayment = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedLoan) return;

    setValidationError("");

    // Validate amount
    if (!repaymentForm.amount || parseFloat(repaymentForm.amount) <= 0) {
      toast({ title: "Error", description: "Please enter a valid total amount", variant: "destructive" });
      return;
    }

    // Validate principal amount (REQUIRED)
    if (!repaymentForm.principalAmount || parseFloat(repaymentForm.principalAmount) <= 0) {
      toast({ title: "Error", description: "Principal amount is required and must be greater than zero", variant: "destructive" });
      return;
    }

    // Validate interest amount (REQUIRED)
    if (!repaymentForm.interestAmount || parseFloat(repaymentForm.interestAmount) < 0) {
      toast({ title: "Error", description: "Interest amount is required (can be zero, but must be entered)", variant: "destructive" });
      return;
    }

    // Validate principal + interest = total
    const principal = parseFloat(repaymentForm.principalAmount);
    const interest = parseFloat(repaymentForm.interestAmount);
    const total = parseFloat(repaymentForm.amount);
    
    if (Math.abs((principal + interest) - total) > 0.01) {
      const sum = principal + interest;
      setValidationError(`Principal (${principal.toFixed(2)}) + Interest (${interest.toFixed(2)}) = ${sum.toFixed(2)}, but Total Amount is ${total.toFixed(2)}. They must match exactly.`);
      toast({ 
        title: "Validation Error", 
        description: "Principal + Interest must equal Total Amount", 
        variant: "destructive" 
      });
      return;
    }

    // More than the loan owes (for example the member paid at the bank AND the salary deduction still ran):
    // repay the loan in full and hold the extra for the member instead of refusing the money.
    let allowOverpayment = false;
    if (total > selectedLoan.outstandingBalance + 0.005) {
      const extra = total - selectedLoan.outstandingBalance;
      const ok = window.confirm(
        `This is ${formatCurrency(extra)} more than the loan still owes (${formatCurrency(selectedLoan.outstandingBalance)}).\n\n` +
        `The loan will be repaid in full and the extra ${formatCurrency(extra)} will be HELD for the member as an overpayment.\n` +
        `The treasurer refunds it, or moves it to the member's savings if the member asks.\n\n` +
        `Record it?`
      );
      if (!ok) return;
      allowOverpayment = true;
    }

    // Validate loan number format and belongs to employee
    if (!repaymentForm.referenceNumber || repaymentForm.referenceNumber.trim() === "") {
      toast({ 
        title: "Error", 
        description: "Please enter the loan number for verification", 
        variant: "destructive" 
      });
      return;
    }

    // Verify loan number matches the selected loan
    if (repaymentForm.referenceNumber.trim() !== selectedLoan.loanNumber) {
      toast({ 
        title: "Error", 
        description: `Loan number mismatch. Expected: ${selectedLoan.loanNumber}`, 
        variant: "destructive" 
      });
      return;
    }

    setSubmitting(true);
    try {
      const response = await nativeFetch(`${API_BASE_URL}/loans/${selectedLoan.id}/repay`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Authorization": `Bearer ${session?.token}`,
        },
        body: JSON.stringify({
          amount: parseFloat(repaymentForm.amount),
          principalAmount: parseFloat(repaymentForm.principalAmount),
          interestAmount: parseFloat(repaymentForm.interestAmount),
          paymentMethod: repaymentForm.paymentMethod,
          referenceNumber: repaymentForm.referenceNumber,
          paymentDate: new Date(repaymentForm.paymentDate).toISOString(),
          allowOverpayment,
        }),
      });

      if (response.ok) {
        let held = 0;
        try { held = Number((await response.json())?.data?.overpaymentHeld || 0); } catch { /* body is optional */ }
        toast({
          title: "Success",
          description: held > 0
            ? `Loan repaid. ${formatCurrency(held)} extra is held for the member (see Loan Overpayments).`
            : "Loan repayment recorded successfully",
        });
        setRepaymentDialogOpen(false);
        setRepaymentForm({
          amount: "",
          principalAmount: "",
          interestAmount: "",
          paymentMethod: "CASH",
          referenceNumber: "",
          paymentDate: new Date().toISOString().split("T")[0],
        });
        setValidationError("");
        // Refresh loan details
        fetchLoanDetails(selectedLoan.id);
      } else {
        const error = await response.json();
        toast({ title: "Error", description: error.message || "Failed to record repayment", variant: "destructive" });
      }
    } catch (error) {
      toast({ title: "Error", description: "Failed to record repayment", variant: "destructive" });
    } finally {
      setSubmitting(false);
    }
  };

  const handleChangeLoan = () => {
    setSelectedLoan(null);
    setRepayments([]);
    setSchedule(null);
  };

  const filteredLoans = loans.filter(l =>
    l.loanNumber.toLowerCase().includes(searchInput.toLowerCase()) ||
    `${`${l.member.firstName} ${l.member.lastName}`}`.toLowerCase().includes(searchInput.toLowerCase()) ||
    l.member.memberNumber.toLowerCase().includes(searchInput.toLowerCase())
  );

  if (!canRecordRepayments) {
    return (
      <div className="flex items-center justify-center h-96">
        <Card className="w-full max-w-md">
          <CardContent className="pt-6 text-center">
            <AlertCircle className="h-12 w-12 mx-auto mb-4 text-amber-500" />
            <h2 className="text-lg font-semibold mb-2">Access Restricted</h2>
            <p className="text-muted-foreground">Only Teller and Treasurer can record loan repayments.</p>
          </CardContent>
        </Card>
      </div>
    );
  }

  return (
    <div>
      <div className="mb-6">
        <h1 className="text-3xl font-bold text-foreground">Loan Repayment Recording</h1>
        <p className="text-muted-foreground">Record and track loan repayments</p>
      </div>

      {!selectedLoan && (
        <Card className="mb-6">
          <CardHeader>
            <CardTitle className="text-base">Select Loan</CardTitle>
          </CardHeader>
          <CardContent>
            <div className="relative mb-4">
              <Search className="absolute left-3 top-3 h-4 w-4 text-muted-foreground" />
              <Input
                placeholder="Search by loan number, member name..."
                value={searchInput}
                onChange={(e) => setSearchInput(e.target.value)}
                className="pl-10"
              />
            </div>

            <div className="border rounded-lg overflow-hidden">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>Loan #</TableHead>
                    <TableHead>Member</TableHead>
                    <TableHead>Employee ID</TableHead>
                    <TableHead className="text-right">Outstanding</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {filteredLoans.length === 0 ? (
                    <TableRow>
                      <TableCell colSpan={4} className="text-center text-muted-foreground py-6">
                        No active loans found
                      </TableCell>
                    </TableRow>
                  ) : (
                    filteredLoans.map((loan) => (
                      <TableRow
                        key={loan.id}
                        className="cursor-pointer hover:bg-accent"
                        onClick={() => handleSelectLoan(loan)}
                      >
                        <TableCell className="font-medium">{loan.loanNumber}</TableCell>
                        <TableCell>{`${loan.member.firstName} ${loan.member.lastName}`}</TableCell>
                        <TableCell>{loan.member.employeeId}</TableCell>
                        <TableCell className="text-right font-semibold">
                          {formatCurrency(loan.outstandingBalance)}
                        </TableCell>
                      </TableRow>
                    ))
                  )}
                </TableBody>
              </Table>
            </div>
          </CardContent>
        </Card>
      )}

      {/* Loan Selected - Show Details */}
      {selectedLoan && (
        <>
          {/* Loan Info Card */}
          <Card className="mb-6 border-blue-200 bg-blue-50">
            <CardContent className="pt-6">
              <div className="flex items-center justify-between mb-4">
                <div>
                  <p className="text-sm text-muted-foreground">Selected Loan</p>
                  <p className="text-lg font-semibold">Loan #{selectedLoan.loanNumber}</p>
                  <p className="text-sm text-muted-foreground">
                    {`${selectedLoan.member.firstName} ${selectedLoan.member.lastName}`}
                  </p>
                  <p className="text-xs text-muted-foreground">
                    Employee ID: {selectedLoan.member.employeeId}
                  </p>
                </div>
                <Button variant="outline" onClick={handleChangeLoan}>
                  Change Loan
                </Button>
              </div>
              
              {/* Bank Details Section */}
              <div className="mt-4 p-3 bg-white rounded border border-blue-200">
                <p className="text-sm font-semibold text-blue-900 mb-2">Disbursement Bank Details:</p>
                <div className="grid grid-cols-2 sm:grid-cols-3 gap-4 text-sm">
                  <div>
                    <p className="text-xs text-muted-foreground">Bank Name</p>
                    <p className="font-medium">{selectedLoan.member.bankName}</p>
                  </div>
                  <div>
                    <p className="text-xs text-muted-foreground">Account Number</p>
                    <p className="font-medium">{selectedLoan.member.bankAccountNumber}</p>
                  </div>
                  <div>
                    <p className="text-xs text-muted-foreground">Branch</p>
                    <p className="font-medium">{selectedLoan.member.bankBranch}</p>
                  </div>
                </div>
              </div>
            </CardContent>
          </Card>

          {/* Amortization Schedule */}
          {schedule && (
            <div className="grid grid-cols-2 md:grid-cols-4 gap-4 mb-6">
              <Card>
                <CardContent className="pt-6">
                  <p className="text-xs text-muted-foreground">Principal</p>
                  <p className="text-lg font-bold">{formatCurrency(schedule.principal)}</p>
                </CardContent>
              </Card>
              <Card>
                <CardContent className="pt-6">
                  <p className="text-xs text-muted-foreground">Total Repaid</p>
                  <p className="text-lg font-bold text-green-600">{formatCurrency(schedule.totalRepaid)}</p>
                </CardContent>
              </Card>
              <Card>
                <CardContent className="pt-6">
                  <p className="text-xs text-muted-foreground">Interest Collected</p>
                  <p className="text-lg font-bold text-blue-600">{formatCurrency(totalInterestCollected)}</p>
                </CardContent>
              </Card>
              <Card>
                <CardContent className="pt-6">
                  <p className="text-xs text-muted-foreground">Outstanding</p>
                  <p className="text-lg font-bold text-red-600">{formatCurrency(schedule.outstandingBalance)}</p>
                </CardContent>
              </Card>
            </div>
          )}

          {/* Record Repayment Button */}
          <div className="mb-6">
            <Button onClick={() => setRepaymentDialogOpen(true)} className="w-full md:w-auto">
              <Plus className="mr-2 h-4 w-4" />
              Record Repayment
            </Button>
          </div>

          {/* Record Repayment Dialog */}
          <Dialog open={repaymentDialogOpen} onOpenChange={setRepaymentDialogOpen}>
            <DialogContent className="max-w-md">
              <DialogHeader>
                <DialogTitle>Record Loan Repayment</DialogTitle>
              </DialogHeader>
              <form onSubmit={handleRecordRepayment} className="space-y-4">
                {validationError && (
                  <Alert variant="destructive">
                    <AlertCircle className="h-4 w-4" />
                    <AlertDescription>{validationError}</AlertDescription>
                  </Alert>
                )}

                <div>
                  <Label className="text-xs">Principal Amount (KES) *</Label>
                  <Input
                    type="number"
                    step="0.01"
                    min="0"
                    value={repaymentForm.principalAmount}
                    onChange={(e) => {
                      setRepaymentForm({ ...repaymentForm, principalAmount: e.target.value });
                      setValidationError("");
                    }}
                    placeholder="Amount toward loan principal"
                    className="text-sm"
                    required
                  />
                  <p className="text-xs text-muted-foreground mt-1">
                    Amount that reduces the principal balance
                  </p>
                </div>

                <div>
                  <Label className="text-xs">Interest Amount (KES) *</Label>
                  <Input
                    type="number"
                    step="0.01"
                    min="0"
                    value={repaymentForm.interestAmount}
                    onChange={(e) => {
                      setRepaymentForm({ ...repaymentForm, interestAmount: e.target.value });
                      setValidationError("");
                    }}
                    placeholder="Amount toward accrued interest"
                    className="text-sm"
                    required
                  />
                  <p className="text-xs text-muted-foreground mt-1">
                    Amount that covers interest (can be zero, but must be entered)
                  </p>
                </div>

                <div className="bg-blue-50 p-3 rounded border border-blue-200">
                  <p className="text-xs font-semibold text-blue-900 mb-2">Calculated Total:</p>
                  <div className="space-y-1">
                    <div className="flex justify-between text-xs">
                      <span>Principal:</span>
                      <span className="font-medium">{repaymentForm.principalAmount ? formatCurrency(parseFloat(repaymentForm.principalAmount)) : "—"}</span>
                    </div>
                    <div className="flex justify-between text-xs">
                      <span>Interest:</span>
                      <span className="font-medium">{repaymentForm.interestAmount ? formatCurrency(parseFloat(repaymentForm.interestAmount)) : "—"}</span>
                    </div>
                    <div className="flex justify-between text-xs border-t border-blue-200 pt-1 mt-1">
                      <span className="font-semibold">Total:</span>
                      <span className="font-bold text-blue-900">
                        {repaymentForm.principalAmount && repaymentForm.interestAmount ? 
                          formatCurrency(parseFloat(repaymentForm.principalAmount) + parseFloat(repaymentForm.interestAmount))
                          : "—"}
                      </span>
                    </div>
                  </div>
                </div>

                <div>
                  <Label className="text-xs">Total Amount (KES) *</Label>
                  <Input
                    type="number"
                    step="0.01"
                    value={repaymentForm.amount}
                    onChange={(e) => {
                      setRepaymentForm({ ...repaymentForm, amount: e.target.value });
                      setValidationError("");
                    }}
                    placeholder="Must equal principal + interest"
                    className="text-sm"
                    required
                  />
                  <p className="text-xs text-muted-foreground mt-1">
                    Outstanding: {formatCurrency(selectedLoan.outstandingBalance)}
                  </p>
                  {repaymentForm.principalAmount && repaymentForm.interestAmount && repaymentForm.amount &&
                    Math.abs((parseFloat(repaymentForm.principalAmount) + parseFloat(repaymentForm.interestAmount)) - parseFloat(repaymentForm.amount)) > 0.01 && (
                    <p className="text-xs text-red-600 mt-1 font-semibold">
                      ✗ Principal + Interest must equal Total
                    </p>
                  )}
                  {repaymentForm.principalAmount && repaymentForm.interestAmount && repaymentForm.amount &&
                    Math.abs((parseFloat(repaymentForm.principalAmount) + parseFloat(repaymentForm.interestAmount)) - parseFloat(repaymentForm.amount)) <= 0.01 && (
                    <p className="text-xs text-green-600 mt-1 font-semibold">
                      ✓ Amounts match
                    </p>
                  )}
                </div>

                <div>
                  <Label className="text-xs">Loan Number (Verification) *</Label>
                  <Input
                    type="text"
                    value={repaymentForm.referenceNumber}
                    onChange={(e) => setRepaymentForm({ ...repaymentForm, referenceNumber: e.target.value })}
                    placeholder={`Enter: ${selectedLoan.loanNumber}`}
                    className="text-sm"
                    required
                  />
                  <p className="text-xs text-muted-foreground mt-1">
                    Enter the loan number to verify this repayment belongs to the correct loan
                  </p>
                </div>

                <div>
                  <Label className="text-xs">Payment Method *</Label>
                  <Select value={repaymentForm.paymentMethod} onValueChange={(value) => setRepaymentForm({ ...repaymentForm, paymentMethod: value })}>
                    <SelectTrigger className="text-sm">
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem value="SALARY_DEDUCTION">Salary Deduction</SelectItem>
                      <SelectItem value="CASH">Cash</SelectItem>
                      <SelectItem value="MPESA">M-Pesa</SelectItem>
                      <SelectItem value="BANK_TRANSFER">Bank Transfer</SelectItem>
                      <SelectItem value="CHEQUE">Cheque</SelectItem>
                      <SelectItem value="OTHER">Other</SelectItem>
                    </SelectContent>
                  </Select>
                </div>

                <div>
                  <Label className="text-xs">Payment Date *</Label>
                  <Input
                    type="date"
                    value={repaymentForm.paymentDate}
                    onChange={(e) => setRepaymentForm({ ...repaymentForm, paymentDate: e.target.value })}
                    className="text-sm"
                    required
                  />
                </div>

                <div className="flex gap-2 pt-4">
                  <Button type="button" variant="outline" onClick={() => setRepaymentDialogOpen(false)} className="flex-1">
                    Cancel
                  </Button>
                  <Button type="submit" disabled={submitting} className="flex-1">
                    {submitting ? "Recording..." : "Record Repayment"}
                  </Button>
                </div>
              </form>
            </DialogContent>
          </Dialog>

          {/* Repayment History */}
          <Card>
            <CardHeader>
              <CardTitle className="text-base">Repayment History ({repayments.length})</CardTitle>
            </CardHeader>
            <CardContent>
              {loading ? (
                <div className="text-center py-8 text-muted-foreground">Loading...</div>
              ) : repayments.length === 0 ? (
                <Alert>
                  <AlertCircle className="h-4 w-4" />
                  <AlertDescription>No repayments recorded yet</AlertDescription>
                </Alert>
              ) : (
                <div className="overflow-x-auto">
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>Date</TableHead>
                        <TableHead>Amount</TableHead>
                        <TableHead>Method</TableHead>
                        <TableHead>Reference</TableHead>
                        <TableHead>Recorded By</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {repayments.map(repayment => (
                        <TableRow key={repayment.id}>
                          <TableCell className="text-sm">
                            {new Date(repayment.paymentDate).toLocaleDateString()}
                          </TableCell>
                          <TableCell className="font-medium">
                            {formatCurrency(repayment.amount)}
                          </TableCell>
                          <TableCell>
                            <Badge variant="outline">{repayment.paymentMethod.replace(/_/g, " ")}</Badge>
                          </TableCell>
                          <TableCell className="text-sm">{repayment.referenceNumber || "—"}</TableCell>
                          <TableCell className="text-sm">{repayment.recordedBy.username}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </div>
              )}
            </CardContent>
          </Card>
        </>
      )}
    </div>
  );
};

export default LoanRepaymentRecording;