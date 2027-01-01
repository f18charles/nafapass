import { Empty, PageTitle } from '../../components/States';

export function ComingSoon({ title }: { title: string }) {
  return (
    <div className="space-y-4">
      <PageTitle>{title}</PageTitle>
      <Empty title="Screen in progress" body="This screen is part of the M7 build." />
    </div>
  );
}
